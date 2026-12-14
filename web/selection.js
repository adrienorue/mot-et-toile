// Les notices restent accessibles une par une dans la galerie. Pour les
// tirages, une même série de feuillets ne doit pas compter comme 170 œuvres.
const ArtSelection = (() => {
  function keys({artist = '', title = '', sourceUrl = ''}) {
    const result = [];
    const name = artist.split(/\s+\(/)[0].trim().toLowerCase();
    if (name && !/^(?:artiste anonyme|anonyme|anonymous|unknown)$/.test(name)) {
      result.push('artist:' + name);
    }
    const label = title.toLowerCase().trim().replace(/\s+/g, ' ');
    if (label) result.push('title:' + label);
    // À Cleveland, les feuillets et volets partagent le numéro d’acquisition.
    const accession = sourceUrl.match(/^https:\/\/(?:www\.)?clevelandart\.org\/art\/(\d{4}\.\d+)(?:[.\/\?#]|$)/i);
    if (accession) result.push('cma:' + accession[1]);
    return result;
  }

  // L’ordre d’entrée est déjà mélangé. Le premier tour sert un exemplaire
  // par série, titre et peintre, les tours suivants distribuent le reste.
  function rounds(items) {
    const next = new Map(), groups = [];
    for (const item of items) {
      const tags = keys(item);
      const round = Math.max(0, ...tags.map(tag => next.get(tag) || 0));
      for (const tag of tags) next.set(tag, round + 1);
      (groups[round] ??= []).push(item);
    }
    return groups;
  }

  function discover(items) {
    const pool = items.slice();
    for (let i = pool.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [pool[i], pool[j]] = [pool[j], pool[i]];
    }
    const first = rounds(pool)[0];
    return first[Math.floor(Math.random() * first.length)];
  }

  return {keys, rounds, discover};
})();

if (typeof module !== 'undefined') module.exports = ArtSelection;
