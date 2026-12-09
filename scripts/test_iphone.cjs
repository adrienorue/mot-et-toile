const assert = require('node:assert/strict');
const test = require('node:test');
const {newPairs, planAlbum} = require('./iphone.cjs');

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
