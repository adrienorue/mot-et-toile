const fs = require('node:fs');
const path = require('node:path');

const ALBUM_SIZE = 200;
const DAILY_SIZE = 20;
const ALBUM_FILENAME = /^(\d{4}-\d{2}-\d{2})-\d{2,3}\.jpg$/;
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
    if (keptWords.has(word) || keptArtworks.has(artwork) || keptFiles.has(entry.file) || !hasImage(entry.file)) continue;
    keptWords.add(word);
    keptArtworks.add(artwork);
    keptFiles.add(entry.file);
    target.push({...entry, artwork});
  }

  return {daily, retained, history, historicalWords, historicalArtworks, previousWords, previousArtworks};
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
  const resize = image => sharp(image).resize(1100, 760, {fit: 'inside'}).png().toBuffer();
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

async function* availableArtworks(candidates, local, loadArtwork, remaining) {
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
        if (image) yield {artwork, image};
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

  const allArtworks = new Map([...local, ...catalog.artworks].map(artwork => [artwork.id, artwork]));
  const candidates = shuffle(allArtworks.values(), seed + 1).filter(artwork => !state.previousArtworks.has(artwork.id));
  const selected = new Set();
  for (const previouslyUsed of [false, true]) {
    const group = candidates.filter(artwork => state.historicalArtworks.has(artwork.id) === previouslyUsed);
    for await (const {artwork, image} of availableArtworks(group, local, loadArtwork, () => count - selected.size)) {
      const match = availableWords.find(({word, key}) => !selected.has(key) && !state.history.has(pairKey(word.id, artwork.id)));
      if (!match) continue;
      const {word, key} = match;
      state.history.add(pairKey(word.id, artwork.id));
      selected.add(key);
      yield {word, artwork, image};
      if (selected.size === count) return;
    }
  }
  throw new Error(`L’album requiert ${count} nouvelles associations distinctes. ${selected.size} tableaux utilisables ont été trouvés.`);
}

const escapeXml = text => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');

function lines(text, length) {
  const result = [''];
  for (const word of text.split(/\s+/)) {
    const index = result.length - 1;
    if (result[index] && result[index].length + word.length >= length) result.push(word);
    else result[index] = `${result[index]} ${word}`.trim();
  }
  return result;
}

async function render(sharp, {word, artwork, image}, file) {
  const {width, height} = await sharp(image).metadata();
  let y = 0;
  let text = '';
  function group(content, size, length, color, style = 'normal') {
    for (const line of lines(content, length)) {
      y += size * 1.22;
      text += `<text x="585" y="${y}" text-anchor="middle" font-family="DejaVu Serif" font-size="${size}" fill="${color}" font-style="${style}">${escapeXml(line)}</text>`;
    }
    y += 18;
  }
  group(word.kind, 31, 43, '#795738');
  group(word.term, 68, 22, '#251f19');
  group(word.definition, 43, 37, '#251f19');
  group(`${artwork.title} · ${artwork.artist}`, 31, 50, '#615f5b', 'italic');
  const scale = Math.min(1, 670 / y);
  const panelHeight = Math.ceil(y * scale + 84);
  const panelTop = 2140 - panelHeight;
  const panel = Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="1170" height="${panelHeight}"><rect x="60" width="1050" height="${panelHeight}" fill="#faf7ef"/><g transform="translate(585 34) scale(${scale}) translate(-585 0)">${text}</g></svg>`);
  await sharp({create: {width: 1170, height: 2532, channels: 3, background: '#20231f'}}).composite([
    {input: image, left: Math.floor((1170 - width) / 2), top: Math.max(635, panelTop - height - 36)},
    {input: panel, left: 0, top: panelTop},
  ]).jpeg({quality: 92}).toFile(file);
}

async function run() {
  const sharp = require('sharp');
  const day = new Date().toISOString().slice(0, 10);
  const assets = 'app/src/main/assets';
  const catalog = read('catalog/latest.json');
  const local = read(path.join(assets, 'artworks.json')).artworks.filter(artwork => artwork.assetPath);
  const previous = fs.existsSync('previous/list.json') ? read('previous/list.json') : [];
  const previousHistory = fs.existsSync('previous/history.json') ? read('previous/history.json') : [];
  const state = planAlbum(previous, previousHistory, catalog, local, day, file => fs.existsSync(path.join('previous', file)));
  const filenames = new Set(previous.map(entry => entry.file));
  fs.mkdirSync('web', {recursive: true});
  const staging = fs.mkdtempSync(path.join('web', '.iphone-'));
  const album = path.join(staging, 'album');
  const daily = path.join(staging, 'daily');
  fs.mkdirSync(album);
  fs.mkdirSync(daily);

  try {
    const count = ALBUM_SIZE - state.daily.length - state.retained.length;
    const loadArtwork = artworkLoader(sharp, assets, local, fetch);
    const generated = [];
    let slot = 1;
    for await (const pair of newPairs(catalog, local, state, count, day, loadArtwork)) {
      while (filenames.has(`${day}-${numberedImage(slot)}`)) slot++;
      if (slot > 999) throw new Error(`Plus de nom de fichier disponible pour le ${day}.`);
      const file = `${day}-${numberedImage(slot++)}`;
      const {word, artwork} = pair;
      await render(sharp, pair, path.join(album, file));
      const credit = [word.term, word.attribution, word.license, word.sourceUrl, artwork.title, artwork.artist, artwork.sourceUrl].filter(Boolean).join(' — ');
      generated.push({day, file, word: word.id, artwork: artwork.id, credit});
    }

    const entries = [...state.daily, ...generated, ...state.retained];
    for (const {file} of [...state.daily, ...state.retained]) {
      fs.copyFileSync(path.join('previous', file), path.join(album, file));
    }
    fs.writeFileSync(path.join(album, 'history.json'), JSON.stringify([...state.history]));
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

module.exports = {planAlbum, newPairs};

if (require.main === module) {
  run().catch(error => {
    console.error(error);
    process.exitCode = 1;
  });
}
