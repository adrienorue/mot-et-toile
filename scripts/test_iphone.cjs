const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const sharp = require('sharp');
const {buildAlbum, LAYOUT_VERSION, newPairs, planAlbum, render} = require('./iphone.cjs');

const today = '2026-12-09';
const yesterday = '2026-12-08';

function fixture(size) {
  const words = Array.from({length: size}, (_, index) => ({id: `w${index}`, term: `Mot ${index}`}));
  const artworks = Array.from({length: size}, (_, index) => ({
    id: `a${index}`,
    sourceUrl: `https://clevelandart.org/art/${index}`,
    imageUrl: `https://openaccess-cdn.clevelandart.org/${index}.jpg`,
  }));
  return {words, artworks};
}

function entry(catalog, index, day, artworkIndex = index) {
  const word = catalog.words[index];
  const artwork = catalog.artworks[artworkIndex];
  return {
    day,
    file: `${day}-${String(index + 1).padStart(2, '0')}.jpg`,
    word: word.id,
    credit: `${word.term} — Titre — Peintre — ${artwork.sourceUrl}`,
  };
}

const anyImage = () => true;
const loaded = async () => ({image: Buffer.from('image')});

async function collect(iterator) {
  const result = [];
  for await (const item of iterator) result.push(item);
  return result;
}

test('la migration récupère les identifiants dans les crédits et conserve 180 fonds uniques', async () => {
  const catalog = fixture(240);
  catalog.words[2].term = '  L’ŒIL ';
  catalog.words[3].term = "l'œil";
  const previous = Array.from({length: 200}, (_, index) => entry(catalog, index, yesterday, index === 1 ? 0 : index));
  previous[12].layoutVersion = LAYOUT_VERSION;
  const state = planAlbum(previous, [], catalog, [], today, file => file !== previous[12].file);
  assert.equal(state.daily.length, 0);
  assert.equal(state.retained.length, 180);
  assert.equal(state.retained[0].artwork, 'a0');
  assert(!state.retained.some(item => ['w1', 'w3', 'w12'].includes(item.word)));
  assert(state.history.has('w1/a0'));
  assert(state.history.has('w12/a12'));
  assert.equal(new Set(state.retained.map(item => item.artwork)).size, 180);
  const pairs = await collect(newPairs(catalog, [], state, 20, today, loaded));
  assert.equal(new Set(pairs.map(item => item.word.id)).size, 20);
  assert.equal(new Set(pairs.map(item => item.artwork.id)).size, 20);
  assert(pairs.every(item => Number(item.word.id.slice(1)) >= 200 && Number(item.artwork.id.slice(1)) >= 200));
});

test('une relance conserve le lot du jour et répare seulement les doublons', async () => {
  const catalog = fixture(240);
  const previous = Array.from({length: 200}, (_, index) => entry(catalog, index, index < 20 ? today : yesterday));
  for (const [index, item] of previous.entries()) item.artwork = catalog.artworks[index].id;
  const complete = planAlbum(previous, [], catalog, [], today, anyImage);
  assert.deepEqual(complete.daily, previous.slice(0, 20));
  assert.deepEqual(complete.retained, previous.slice(20));
  assert.deepEqual(await collect(newPairs(catalog, [], complete, 0, today, () => assert.fail('chargement inutile'))), []);

  const duplicate = {...previous[1], artwork: previous[0].artwork};
  const damaged = planAlbum([previous[0], duplicate, ...previous.slice(2)], [], catalog, [], today, anyImage);
  assert.deepEqual(damaged.daily, [previous[0], ...previous.slice(2, 20)]);
  assert.equal(damaged.retained.length, 180);
  const repairs = await collect(newPairs(catalog, [], damaged, 200 - damaged.daily.length - damaged.retained.length, today, loaded));
  assert.equal(repairs.length, 1);
  assert(damaged.history.has(`w1/${previous[0].artwork}`));
});

test('les doublons nombreux sont remplacés sans limiter la migration à vingt fonds', async () => {
  const catalog = fixture(240);
  const previous = Array.from({length: 200}, (_, index) => entry(catalog, index, yesterday, index < 25 ? 0 : index));
  const state = planAlbum(previous, [], catalog, [], today, anyImage);
  assert.equal(state.retained.length, 176);
  const pairs = await collect(newPairs(catalog, [], state, 200 - state.retained.length, today, loaded));
  assert.equal(pairs.length, 24);
  const next = [...pairs.map(({word, artwork}, index) => ({...entry(catalog, Number(word.id.slice(1)), today), file: `${today}-${index + 10}.jpg`, artwork: artwork.id})), ...state.retained];
  const nextState = planAlbum(next, [...state.history], catalog, [], '2026-12-10', anyImage);
  assert.equal(nextState.retained.length, 180);
});

test('les termes et tableaux inédits sont prioritaires puis les anciennes associations restent exclues', async () => {
  const catalog = fixture(5);
  const state = planAlbum([entry(catalog, 0, yesterday)], ['w1/a1', 'w2/a2', 'w3/a3'], catalog, [], today, anyImage);
  const pairs = await collect(newPairs(catalog, [], state, 2, today, loaded));
  assert.equal(pairs[0].word.id, 'w4');
  assert.equal(pairs[0].artwork.id, 'a4');
  assert.notEqual(pairs[1].word.id, 'w0');
  assert.notEqual(pairs[1].artwork.id, 'a0');
  assert.notEqual(pairs[1].word.id.slice(1), pairs[1].artwork.id.slice(1));
});

test('les remplacements réseau épuisent les fichiers locaux distincts une seule fois', async () => {
  const catalog = fixture(120);
  const local = catalog.artworks.slice(0, 41);
  const localIds = new Set(local.map(artwork => artwork.id));
  const state = planAlbum([], [], catalog, local, today, anyImage);
  const selected = [];
  let requests = 0;
  await assert.rejects(async () => {
    for await (const {artwork} of newPairs(catalog, local, state, 42, today, async candidate => {
      if (localIds.has(candidate.id)) return {image: Buffer.from('image')};
      requests++;
      return {offline: true};
    })) selected.push(artwork.id);
  }, /41 tableaux utilisables/);
  assert.equal(selected.length, 41);
  assert.equal(new Set(selected).size, 41);
  assert(requests > 5 && requests < 25);
});

test('le nouveau cadrage régénère une seule fois les 200 duos et préserve la rotation et l’historique', async () => {
  const catalog = fixture(250);
  const previous = Array.from({length: 200}, (_, index) => entry(catalog, index, index < 20 ? today : yesterday));
  const priorFiles = new Set(previous.map(item => item.file));
  const rendered = [];
  const first = await buildAlbum(previous, ['w249/a249'], catalog, [], today, {
    hasImage: () => assert.fail('Le rendu repart de l’œuvre d’origine'),
    copyImage: () => assert.fail('Le JPEG de l’ancien cadrage ne doit pas revenir'),
    renderImage: ({word, artwork}, file) => rendered.push({word: word.id, artwork: artwork.id, file}),
    loadArtwork: loaded,
  });
  assert.equal(first.entries.length, 200);
  assert.equal(first.history.length, 201);
  assert(first.history.includes('w249/a249'));
  assert.deepEqual(first.entries.map(item => item.day), previous.map(item => item.day));
  assert.deepEqual(first.entries.map(item => item.word), previous.map(item => item.word));
  assert.deepEqual(first.entries.map(item => item.credit), previous.map(item => item.credit));
  assert.deepEqual(
    first.entries.map(({word, artwork, file}) => ({word, artwork, file})),
    rendered,
  );
  assert(first.entries.every(item => item.layoutVersion === LAYOUT_VERSION && !priorFiles.has(item.file)));

  const copied = [];
  const io = {
    hasImage: anyImage,
    copyImage: file => copied.push(file),
    renderImage: () => assert.fail('Pas de régénération du même cadrage'),
    loadArtwork: () => assert.fail('Pas de chargement du même cadrage'),
  };
  assert.deepEqual(await buildAlbum(first.entries, first.history, catalog, [], today, io), first);
  assert.deepEqual(copied, first.entries.map(item => item.file));

  copied.length = 0;
  const next = await buildAlbum(first.entries, first.history, catalog, [], '2026-12-10', {
    ...io, loadArtwork: loaded, renderImage: () => {},
  });
  assert.deepEqual(copied, first.entries.slice(0, 180).map(item => item.file));
  assert.deepEqual(next.entries.slice(20), first.entries.slice(0, 180));
  assert.equal(next.history.length, 221);
  assert(first.history.every(pair => next.history.includes(pair)));
});

test('une œuvre ancienne indisponible est remplacée et reste dans l’historique', async () => {
  const catalog = fixture(220);
  const previous = Array.from({length: 200}, (_, index) => entry(catalog, index, today));
  const result = await buildAlbum(previous, [], catalog, [], today, {
    hasImage: anyImage,
    copyImage: () => assert.fail('Le JPEG de l’ancien cadrage ne doit pas revenir'),
    renderImage: () => {},
    loadArtwork: async artwork => artwork.id === 'a6' ? {} : loaded(),
  });
  assert.equal(result.entries.length, 200);
  assert.equal(result.entries.filter(item => Number(item.word.slice(1)) < 200).length, 199);
  assert(!result.entries.some(item => item.artwork === 'a6' || item.word === 'w6'));
  assert(result.history.includes('w6/a6'));
  assert.equal(result.history.length, 201);
});

test('les JPEG iPhone contiennent les œuvres entières et la légende dans la zone centrale', async t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'iphone-cadrage-'));
  t.after(() => fs.rmSync(directory, {recursive: true, force: true}));
  const word = {
    kind: 'locution adverbiale · littéraire',
    term: 'La confiance est silencieuse, l’insécurité est bruyante',
    definition: 'S’apprêter à raccrocher lors d’une conversation téléphonique, généralement parce qu’elle s’éternise ou ennuie, en prétextant une cause externe.',
  };
  const artwork = {
    title: 'Vue & perspective du château avec les enfants, les gardiens, une mère et un passant qui revient de la ville à la tombée de la nuit',
    artist: 'Atelier <anonyme>, École française du XIXe siècle, attribution provisoire',
  };
  for (const [sourceWidth, sourceHeight] of [[1600, 500], [500, 1600]]) {
    const image = await sharp({create: {
      width: sourceWidth, height: sourceHeight, channels: 3, background: '#c83c22',
    }}).png().toBuffer();
    const file = path.join(directory, `${sourceWidth}.jpg`);
    await render(sharp, {word, artwork, image}, file);
    const {data, info} = await sharp(file).raw().toBuffer({resolveWithObject: true});
    assert.deepEqual([info.width, info.height], [1179, 2556]);

    const figure = {left: info.width, right: -1, top: info.height, bottom: -1};
    const caption = {...figure};
    for (let y = 0; y < info.height; y++) {
      for (let x = 0; x < info.width; x++) {
        const index = (y * info.width + x) * info.channels;
        const red = data[index], green = data[index + 1], blue = data[index + 2];
        const bounds = red > 165 && green < 85 && blue < 60 ? figure
          : red > 225 && green > 225 && blue > 210 ? caption : null;
        if (!bounds) continue;
        bounds.left = Math.min(bounds.left, x);
        bounds.right = Math.max(bounds.right, x);
        bounds.top = Math.min(bounds.top, y);
        bounds.bottom = Math.max(bounds.bottom, y);
      }
    }

    for (const bounds of [figure, caption]) {
      assert(bounds.left >= Math.ceil(info.width * .1));
      assert(bounds.right < Math.floor(info.width * .9));
      assert(bounds.top >= Math.ceil(info.height * .27));
      assert(bounds.bottom < Math.floor(info.height * .74));
      assert(Math.abs(bounds.left + bounds.right - (info.width - 1)) <= 2);
    }
    assert(figure.bottom < caption.top - 20);
    const width = figure.right - figure.left + 1;
    const height = figure.bottom - figure.top + 1;
    assert(Math.abs(width - height * sourceWidth / sourceHeight) < 4);
  }
});

test('les anciennes images ne réintroduisent ni les termes retirés, ni les feuillets écartés', async () => {
  const full = fixture(230);
  const local = full.artworks.slice(0, 3);
  const catalog = {words: full.words.slice(1), artworks: full.artworks.slice(2)};
  const previous = [0, 1, 2].map(i => ({...entry(full, i, yesterday), artwork: 'a' + i, layoutVersion: LAYOUT_VERSION}));
  const state = planAlbum(previous, [], catalog, local, today, anyImage);
  assert.deepEqual(state.retained, previous.slice(2));
  assert(state.history.has('w0/a0') && state.history.has('w1/a1'));
  const fresh = planAlbum([], [], catalog, local, today, anyImage);
  const pairs = await collect(newPairs(catalog, local, fresh, 228, today, loaded));
  assert(!pairs.some(({artwork}) => ['a0', 'a1'].includes(artwork.id)));
});

test('la diversité tient compte des feuillets conservés et des téléchargements simultanés', async () => {
  const catalog = fixture(11);
  const {keys, rounds} = require('../web/selection.js');
  const arts = catalog.artworks;
  arts.forEach((art, i) => {
    art.artist = i < 3 ? 'Artiste anonyme' : i < 6 ? 'Monet (French, 1840–1926)' : i === 6 ? 'Monet' : 'Auteur ' + i;
    art.title = i < 8 ? 'Titre ' + i : 'Landscape';
    if (i < 2) art.sourceUrl = 'https://clevelandart.org/art/1962.279.' + i + '.a';
  });
  const state = planAlbum([entry(catalog, 0, yesterday),entry(catalog, 1, yesterday)], [], catalog, [], today, anyImage);
  assert.equal(state.retained.length, 1);
  const pairs = await collect(newPairs(catalog, [], state, 4, today, loaded));
  const tags = [arts[0], ...pairs.map(p => p.artwork)].flatMap(keys);
  assert.equal(new Set(tags).size, tags.length);
  assert(pairs.some(pair => pair.artwork.id === 'a2'));
  assert.equal(rounds(arts)[0].length, 5);
  assert.equal(rounds(arts).flat().length, 11);
});
