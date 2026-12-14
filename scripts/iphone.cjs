const fs = require('node:fs');
const path = require('node:path');

const {keys: artKeys, rounds} = require('../web/selection.js');

const ALBUM_SIZE = 200;
const DAILY_SIZE = 20;
const LAYOUT_VERSION = 2;
const ALBUM_FILENAME = /^(\d{4}-\d{2}-\d{2})-\d{2,3}\.jpg$/;
const WIDTH = 1179;
const HEIGHT = 2556;
const SIDE = Math.ceil(WIDTH * .10);
const SAFE_WIDTH = WIDTH - 2 * SIDE;
const SAFE_TOP = Math.ceil(HEIGHT * .27);
const SAFE_BOTTOM = Math.floor(HEIGHT * .74);
const SAFE_HEIGHT = SAFE_BOTTOM - SAFE_TOP;
const MUSEUM_HOSTS = new Set(['images.metmuseum.org', 'openaccess-cdn.clevelandart.org']);
const DOWNLOADS_PER_BATCH = 5;
const SOURCE_FAILURE_LIMIT = 5;
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'));
const creditParts = credit => credit?.split(' — ') ?? [];
const pairKey = (word, artwork) => `${word}/${artwork}`;
const numberedImage = number => `${String(number).padStart(2, '0')}.jpg`;

function normalizeWord(term) {
  return `term:${term.normalize('NFKC').toLocaleLowerCase('fr').replace(/[’ʼ]/gu, "'").trim().replace(/\s+/gu, ' ')}`;
}

function wordIdentity(word, credit, terms) {
  const term = terms.get(word) ?? creditParts(credit)[0];
  return term ? normalizeWord(term) : `id:${word}`;
}

function planAlbum(previous, previousHistory, catalog, local, day, hasImage) {
  const terms = new Map(catalog.words.map(word => [word.id, word.term]));
  const eligible = new Map(catalog.artworks.map(artwork => [artwork.id, artwork]));
  const usedKeys = new Set();
  const artworkIds = new Map([...local, ...catalog.artworks].map(artwork => [artwork.sourceUrl, artwork.id]));
  const history = new Set(previousHistory);
  const historicalWords = new Set();
  const historicalArtworks = new Set();
  const previousWords = new Set();
  const previousArtworks = new Set();
  const keptWords = new Set();
  const keptArtworks = new Set();
  const keptFiles = new Set();
  const daily = [];
  const retained = [];
  const sameDay = previous[0]?.day === day;
  const retainLimit = ALBUM_SIZE - DAILY_SIZE;

  for (const pair of history) {
    const [word, artwork] = pair.split('/');
    historicalWords.add(wordIdentity(word, undefined, terms));
    historicalArtworks.add(artwork);
  }

  for (const [index, entry] of previous.entries()) {
    const validCredit = typeof entry.credit === 'string';
    const savedArtwork = typeof entry.artwork === 'string' ? entry.artwork : undefined;
    const artwork = savedArtwork || (validCredit && artworkIds.get(creditParts(entry.credit).at(-1)));
    const word = typeof entry.word === 'string' && entry.word && wordIdentity(entry.word, validCredit ? entry.credit : undefined, terms);
    if (word) {
      historicalWords.add(word);
      previousWords.add(word);
    }
    if (artwork) {
      historicalArtworks.add(artwork);
      previousArtworks.add(artwork);
    }
    if (word && artwork) history.add(pairKey(entry.word, artwork));

    const target = sameDay && index < DAILY_SIZE ? daily : retained;
    if (target === daily && entry.day !== day) continue;
    if (!word || !artwork || !validCredit || typeof entry.file !== 'string' || ALBUM_FILENAME.exec(entry.file)?.[1] !== entry.day) continue;
    if (target === retained && retained.length >= retainLimit) continue;
    if (keptWords.has(word) || keptArtworks.has(artwork) || keptFiles.has(entry.file)) continue;
    // Keep retired entries in history only, even when the previous JPEG exists.
    if (!terms.has(entry.word) || !eligible.has(artwork)) continue;
    const keys = artKeys(eligible.get(artwork));
    if (keys.some(key => usedKeys.has(key))) continue;
    if (entry.layoutVersion === LAYOUT_VERSION && !hasImage(entry.file)) continue;
    keys.forEach(key => usedKeys.add(key));
    keptWords.add(word);
    keptArtworks.add(artwork);
    keptFiles.add(entry.file);
    target.push({...entry, artwork});
  }

  return {daily, retained, usedKeys, history, historicalWords, historicalArtworks, previousWords, previousArtworks};
}

function shuffle(items, seed) {
  const shuffled = [...items];
  for (let index = shuffled.length - 1; index > 0; index--) {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    const other = seed % (index + 1);
    [shuffled[index], shuffled[other]] = [shuffled[other], shuffled[index]];
  }
  return shuffled;
}

function museumUrl(artwork) {
  try {
    const url = new URL(artwork.imageUrl);
    if (url.protocol === 'https:' && MUSEUM_HOSTS.has(url.hostname)) return url;
  } catch {
    // Une URL incorrecte rend l'image distante indisponible.
  }
}

function artworkLoader(sharp, assetDirectory, local, request) {
  const localPaths = new Map(local.map(artwork => [artwork.id, path.join(assetDirectory, artwork.assetPath)]));
  const resize = image => sharp(image).autoOrient()
    .resize(SAFE_WIDTH, SAFE_HEIGHT, {fit: 'inside', withoutEnlargement: true}).png().toBuffer();
  return async (artwork, url) => {
    if (localPaths.has(artwork.id)) {
      try {
        return {image: await resize(localPaths.get(artwork.id))};
      } catch {
        // Le fichier distant reste utilisable si la copie locale est illisible.
      }
    }
    if (!url) return {};
    let data;
    try {
      const response = await request(url, {signal: AbortSignal.timeout(12000), redirect: 'error'});
      if (!response.ok) return {offline: response.status === 403 || response.status === 429 || response.status >= 500};
      data = Buffer.from(await response.arrayBuffer());
    } catch {
      return {offline: true};
    }
    if (data.length >= 12000000) return {offline: false};
    try {
      return {image: await resize(data), offline: false};
    } catch {
      return {offline: false};
    }
  };
}

async function* availableArtworks(candidates, local, loadArtwork, remaining, allowed = () => true) {
  const localIds = new Set(local.map(artwork => artwork.id));
  const retry = [];
  for (const queue of [candidates, retry]) {
    const failures = new Map();
    let cursor = 0;
    while (cursor < queue.length) {
      const batch = [];
      const batchSize = Math.min(DOWNLOADS_PER_BATCH, remaining());
      while (cursor < queue.length && batch.length < batchSize) {
        const artwork = queue[cursor++];
        if (!allowed(artwork)) continue;
        const url = museumUrl(artwork);
        if (!localIds.has(artwork.id) && (!url || failures.get(url.hostname) >= SOURCE_FAILURE_LIMIT)) {
          if (url && queue === candidates) retry.push(artwork);
          continue;
        }
        batch.push({artwork, url});
      }
      const results = await Promise.all(batch.map(({artwork, url}) => loadArtwork(artwork, url)));
      for (const [index, {artwork, url}] of batch.entries()) {
        const {image, offline} = results[index];
        if (url && offline !== undefined) failures.set(url.hostname, offline ? (failures.get(url.hostname) ?? 0) + 1 : 0);
        if (image && allowed(artwork)) yield {artwork, image};
        else if (offline && queue === candidates) retry.push(artwork);
      }
    }
  }
}

async function* newPairs(catalog, local, state, count, day, loadArtwork) {
  if (!count) return;
  const seed = Number(day.replaceAll('-', ''));
  const words = shuffle(catalog.words, seed).map(word => ({word, key: normalizeWord(word.term)}));
  const availableWords = words.filter(({key}) => !state.previousWords.has(key));
  availableWords.sort((a, b) => Number(state.historicalWords.has(a.key)) - Number(state.historicalWords.has(b.key)));
  if (new Set(availableWords.map(({key}) => key)).size < count) {
    throw new Error(`L’album requiert ${count} mots distincts absents de l’album précédent.`);
  }

  // Local copies only improve availability. Eligibility comes from the live feed.
  const allowed = art => !artKeys(art).some(key => state.usedKeys.has(key));
  const candidates = shuffle(catalog.artworks, seed + 1).filter(artwork => !state.previousArtworks.has(artwork.id));
  const selected = new Set();
  for (const previouslyUsed of [false, true]) {
    const pool = candidates.filter(artwork => state.historicalArtworks.has(artwork.id) === previouslyUsed && allowed(artwork));
    // Shuffle again after grouping. Otherwise the most prolific series would
    // almost always win the first few slots. Subsequent rounds are backups.
    const groups = rounds(pool);
    const group = groups.length > 1 ? groups.flatMap((round, index) => shuffle(round, seed + 2 + index)) : pool;
    for await (const {artwork, image} of availableArtworks(group, local, loadArtwork, () => count - selected.size, allowed)) {
      const match = availableWords.find(({word, key}) => !selected.has(key) && !state.history.has(pairKey(word.id, artwork.id)));
      if (!match) continue;
      const {word, key} = match;
      state.history.add(pairKey(word.id, artwork.id));
      selected.add(key);
      artKeys(artwork).forEach(tag => state.usedKeys.add(tag));
      yield {word, artwork, image};
      if (selected.size === count) return;
    }
  }
  throw new Error(`L’album requiert ${count} nouvelles associations distinctes. ${selected.size} tableaux utilisables ont été trouvés.`);
}

const escapeXml = text => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');

async function render(sharp, {word, artwork, image}, file) {
  const padding = 34;
  const gap = 28;
  const groups = [
    {content: word.kind, size: 31, compactSize: 28, color: '#795738', after: 12},
    {content: word.term, size: 74, compactSize: 65, color: '#251f19', after: 19},
    {content: word.definition, size: 47, compactSize: 42, color: '#251f19', after: 22},
    {content: [artwork.title, artwork.artist].filter(Boolean).join(' · '), size: 33, compactSize: 29, color: '#615f5b', after: 0, italic: true},
  ];
  async function caption(compact) {
    let top = padding;
    const layers = [];
    for (const {content, size, compactSize, color, after, italic} of groups) {
      if (!content?.trim()) continue;
      const {data, info} = await sharp({text: {
        text: `<span foreground="${color}">${escapeXml(content.trim())}</span>`,
        font: `DejaVu Serif${italic ? ' Italic' : ''} ${compact ? compactSize : size}`,
        width: SAFE_WIDTH - 2 * padding,
        align: 'centre',
        spacing: 3,
        wrap: 'word-char',
        rgba: true,
      }}).png().toBuffer({resolveWithObject: true});
      layers.push({input: data, left: Math.floor((SAFE_WIDTH - info.width) / 2), top});
      top += info.height + after;
    }
    return {layers, height: top + padding};
  }
  let card = await caption(false);
  if (card.height > SAFE_HEIGHT - gap - 440) card = await caption(true);
  const availableArtHeight = SAFE_HEIGHT - gap - card.height;
  if (availableArtHeight < 1) throw new Error(`La légende de « ${word.term} » dépasse la zone de composition.`);
  const painting = await sharp(image)
    .resize(SAFE_WIDTH, availableArtHeight, {fit: 'inside'}).png().toBuffer({resolveWithObject: true});
  const top = SAFE_TOP + Math.floor((SAFE_HEIGHT - painting.info.height - gap - card.height) / 2);
  const panel = await sharp({create: {
    width: SAFE_WIDTH, height: card.height, channels: 3, background: '#faf7ef',
  }}).composite(card.layers).png().toBuffer();
  await sharp({create: {width: WIDTH, height: HEIGHT, channels: 3, background: '#20231f'}}).composite([
    {input: painting.data, left: Math.floor((WIDTH - painting.info.width) / 2), top},
    {input: panel, left: SIDE, top: top + painting.info.height + gap},
  ]).jpeg({quality: 92}).toFile(file);
}

function albumFilenames(previous) {
  const filenames = new Set(previous.map(entry => entry.file));
  const nextSlots = new Map();
  return day => {
    let slot = nextSlots.get(day) ?? 1;
    while (filenames.has(`${day}-${numberedImage(slot)}`)) slot++;
    if (slot > 999) throw new Error(`Plus de nom de fichier disponible pour le ${day}.`);
    nextSlots.set(day, slot + 1);
    return `${day}-${numberedImage(slot)}`;
  };
}

async function buildAlbum(previous, previousHistory, catalog, local, day, {hasImage, copyImage, renderImage, loadArtwork}) {
  const state = planAlbum(previous, previousHistory, catalog, local, day, hasImage);
  const nextFilename = albumFilenames(previous);
  const keep = [...state.daily, ...state.retained];
  const refreshed = new Map();
  const stale = new Map();
  const words = new Map(catalog.words.map(word => [word.id, word]));
  const artworks = new Map([...local, ...catalog.artworks].map(artwork => [artwork.id, artwork]));
  for (const entry of keep) {
    if (entry.layoutVersion === LAYOUT_VERSION) {
      copyImage(entry.file);
      refreshed.set(entry.file, entry);
    } else if (words.has(entry.word) && artworks.has(entry.artwork)) {
      stale.set(entry.artwork, entry);
    }
  }
  const candidates = [...stale.keys()].map(id => artworks.get(id));
  for await (const {artwork, image} of availableArtworks(candidates, local, loadArtwork, () => DOWNLOADS_PER_BATCH)) {
    const entry = stale.get(artwork.id);
    const file = nextFilename(entry.day);
    await renderImage({word: words.get(entry.word), artwork, image}, file);
    refreshed.set(entry.file, {...entry, file, layoutVersion: LAYOUT_VERSION});
  }

  const current = state.daily.map(entry => refreshed.get(entry.file)).filter(Boolean);
  const retained = state.retained.map(entry => refreshed.get(entry.file)).filter(Boolean);
  const count = ALBUM_SIZE - current.length - retained.length;
  const generated = [];
  for await (const pair of newPairs(catalog, local, state, count, day, loadArtwork)) {
    const file = nextFilename(day);
    const {word, artwork} = pair;
    await renderImage(pair, file);
    const credit = [word.term, word.attribution, word.license, word.sourceUrl, artwork.title, artwork.artist, artwork.sourceUrl].filter(Boolean).join(' — ');
    generated.push({day, file, word: word.id, artwork: artwork.id, credit, layoutVersion: LAYOUT_VERSION});
  }
  return {entries: [...current, ...generated, ...retained], history: [...state.history]};
}

async function run() {
  const sharp = require('sharp');
  const day = new Date().toISOString().slice(0, 10);
  const assets = 'app/src/main/assets';
  const catalog = read('catalog/latest.json');
  const local = read(path.join(assets, 'artworks.json')).artworks.filter(artwork => artwork.assetPath);
  const previous = fs.existsSync('previous/list.json') ? read('previous/list.json') : [];
  const previousHistory = fs.existsSync('previous/history.json') ? read('previous/history.json') : [];
  fs.mkdirSync('web', {recursive: true});
  const staging = fs.mkdtempSync(path.join('web', '.iphone-'));
  const album = path.join(staging, 'album');
  const daily = path.join(staging, 'daily');
  fs.mkdirSync(album);
  fs.mkdirSync(daily);

  try {
    const {entries, history} = await buildAlbum(previous, previousHistory, catalog, local, day, {
      hasImage: file => fs.existsSync(path.join('previous', file)),
      copyImage: file => fs.copyFileSync(path.join('previous', file), path.join(album, file)),
      renderImage: (pair, file) => render(sharp, pair, path.join(album, file)),
      loadArtwork: artworkLoader(sharp, assets, local, fetch),
    });
    fs.writeFileSync(path.join(album, 'history.json'), JSON.stringify(history));
    fs.writeFileSync(path.join(album, 'list.json'), JSON.stringify(entries));
    const credits = entries.slice(0, DAILY_SIZE).map((entry, index) => {
      const name = numberedImage(index + 1);
      fs.copyFileSync(path.join(album, entry.file), path.join(daily, name));
      return `${name} — ${entry.credit}`;
    });
    fs.writeFileSync(path.join(daily, 'sources.txt'), credits.join('\n'));
    fs.copyFileSync(path.join(daily, '01.jpg'), path.join(staging, 'daily.jpg'));

    for (const name of ['album', 'daily', 'daily.jpg']) {
      const destination = path.join('web', name);
      fs.rmSync(destination, {recursive: true, force: true});
      fs.renameSync(path.join(staging, name), destination);
    }
  } finally {
    fs.rmSync(staging, {recursive: true, force: true});
  }
}

module.exports = {planAlbum, newPairs, buildAlbum, render, LAYOUT_VERSION};

if (require.main === module) {
  run().catch(error => {
    console.error(error);
    process.exitCode = 1;
  });
}
