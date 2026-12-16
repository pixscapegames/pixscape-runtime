import Ajv2020 from 'ajv/dist/2020.js';
import { readFileSync, existsSync, readdirSync, mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { resolve, join, dirname, basename, extname } from 'node:path';
import { fileURLToPath } from 'node:url';

const schemaRoot = dirname(fileURLToPath(import.meta.url));
const base = 'https://pixscape.games/schemas/pixscape/';
const ajv = new Ajv2020({ allErrors: true, strict: false, strictNumbers: true });
const schemas = new Map();
const failures = [];
let checked = 0;

function walk(dir) {
  for (const item of readdirSync(dir, { withFileTypes: true })) {
    if (item.isDirectory()) {
      if (!['node_modules', '.npm-cache'].includes(item.name)) walk(join(dir, item.name));
    } else if (item.name.endsWith('.schema.json')) {
      const path = join(dir, item.name);
      const schema = JSON.parse(readFileSync(path, 'utf8'));
      const relative = path.slice(schemaRoot.length + 1).replaceAll('\\', '/');
      if (schema.$id !== base + relative) throw new Error(`${relative}: $id must match public path`);
      if (!ajv.validateSchema(schema)) throw new Error(`${relative}: invalid schema ${ajv.errorsText()}`);
      schemas.set(relative, schema);
      ajv.addSchema(schema);
    }
  }
}
walk(schemaRoot);
for (const name of schemas.keys()) ajv.getSchema(base + name); // compile and resolve all refs locally

function error(where, message) { failures.push(`${where}: ${message}`); }
function readJson(path) {
  try { return JSON.parse(readFileSync(path, 'utf8')); }
  catch (e) { error(path, `invalid or missing JSON: ${e.message}`); return null; }
}
function check(name, value, where) {
  if (value === null) return;
  const valid = ajv.getSchema(base + name);
  if (!valid(value)) error(where, ajv.errorsText(valid.errors, { separator: '; ' }));
  checked++;
}
function requiredFile(path, why) {
  if (!existsSync(path)) error(path, `missing ${why}`);
  return existsSync(path);
}
function safe(root, relative) {
  const result = resolve(root, relative);
  if (!(result === resolve(root) || result.startsWith(resolve(root) + '\\') || result.startsWith(resolve(root) + '/'))) {
    error(relative, 'path escapes export root');
    return null;
  }
  return result;
}
function singleAssetName(value, directory, extension) {
  if (typeof value !== 'string') return null;
  let name = value.trim().replaceAll('\\', '/');
  if (name.startsWith(directory + '/')) name = name.slice(directory.length + 1);
  if (!name || name.includes('/') || name.includes(':') || name === '..') return null;
  if (!name.endsWith(extension)) name += extension;
  return name;
}
function atlasPages(path) {
  if (!requiredFile(path, 'atlas descriptor')) return new Set();
  const lines = readFileSync(path, 'utf8').split(/\r?\n/);
  const ids = new Set();
  // TextureAtlas page headers are filename lines immediately followed by `size:`.
  for (let i = 0; i + 1 < lines.length; i++) {
    if (/^[^\s:][^:]*$/.test(lines[i]) && /^size:\s*\d+\s*,\s*\d+/.test(lines[i + 1].trim())) {
      requiredFile(join(dirname(path), lines[i].trim()), 'atlas page');
    }
    const region = lines[i].trim().match(/__a([0-9]+)$/);
    if (region) ids.add(Number(region[1]));
  }
  return ids;
}
function loadTileAnimations(root) {
  const path = join(root, 'tiled-animations.json');
  const byId = new Map();
  if (!existsSync(path)) return byId;
  const registry = readJson(path);
  check('tiled-animations/1.schema.json', registry, path);
  if (!Array.isArray(registry?.animations)) return byId;
  for (const animation of registry.animations) {
    const { id, frameAssetIds, frameDurationsMs } = animation || {};
    if (!Number.isInteger(id) || id <= 0) {
      error(path, 'Tiled animation requires a positive ID');
      continue;
    }
    if (byId.has(id)) {
      error(path, `duplicate Tiled animation ID ${id}`);
      continue;
    }
    if (!Array.isArray(frameAssetIds) || !frameAssetIds.length ||
        !Array.isArray(frameDurationsMs) || frameDurationsMs.length !== frameAssetIds.length) {
      error(path, `Tiled animation ${id} requires at least one frame and one duration per frame`);
      continue;
    }
    // TileAnimationDef stores the total in a signed Java int, even for unused animations.
    let totalMs = 0;
    for (const duration of frameDurationsMs) {
      if (!Number.isInteger(duration) || duration <= 0) break; // Reported by the schema.
      totalMs += duration;
      if (totalMs > 2147483647) {
        error(path, `Tiled animation ${id} total duration exceeds 2147483647 ms`);
        break;
      }
    }
    byId.set(id, animation);
  }
  return byId;
}
function validateScene(scene, path) {
  check('scene/8.schema.json', scene, path);
  const dependencies = { assetIds: new Set(), tileIds: new Set(), effects: new Set() };
  if (!scene?.componentIdentifiers || !scene?.archetypes || !scene?.entities) return dependencies;
  const componentTypes = schemas.get('components/8.schema.json');
  const byAlias = new Map();
  for (const [fqcn, alias] of Object.entries(scene.componentIdentifiers)) {
    if (byAlias.has(alias)) error(path, `duplicate Artemis alias ${alias}`);
    byAlias.set(alias, fqcn);
  }
  for (const [id, aliases] of Object.entries(scene.archetypes)) {
    if (!Array.isArray(aliases)) continue;
    if (new Set(aliases).size !== aliases.length) error(path, `archetype ${id} repeats an alias`);
    for (const alias of aliases) {
      if (!byAlias.has(alias)) error(path, `archetype ${id} has unresolved alias ${alias}`);
    }
  }
  for (const [id, entity] of Object.entries(scene.entities)) {
    const where = `${path} entity ${id}`;
    const inherited = scene.archetypes[String(entity.archetype)];
    if (!Array.isArray(inherited)) { error(where, `missing archetype ${entity.archetype}`); continue; }
    const effective = new Set(inherited);
    for (const alias of Object.keys(entity.components || {})) effective.add(alias);
    const names = new Set();
    for (const alias of effective) {
      const fqcn = byAlias.get(alias);
      if (!fqcn) { error(where, `unresolved Artemis alias ${alias}`); continue; }
      const name = componentTypes['x-pixscape-components'][fqcn];
      if (!name) { error(where, `unsupported exported component type ${fqcn}`); continue; }
      names.add(name);
      if (Object.hasOwn(entity.components || {}, alias)) {
        const value = entity.components[alias];
        check('components/8.schema.json#/$defs/' + name, value, `${where} ${fqcn}`);
        if (name === 'AssetRefComponent' && value?.assetId > 0) dependencies.assetIds.add(value.assetId);
        if (name === 'TiledLayerComponent') {
          const tiles = value?.tileAssetIds;
          if (!Array.isArray(tiles?.items)) continue;
          for (const id of tiles.items.slice(0, tiles.size || 0)) {
            if (id > 0) dependencies.tileIds.add(id);
          }
        }
        if (name === 'ParticleEmitterComponent' && value?.effectPath) dependencies.effects.add(value.effectPath);
      }
    }
    if (names.has('LayerComponent') && names.has('EntityIndexComponent')) {
      error(where, 'LayerComponent and EntityIndexComponent coexist (including archetype-only components)');
    }
  }
  return dependencies;
}
function validateGameObject(asset, path) {
  check('game-object/7.schema.json', asset, path);
  if (!Array.isArray(asset?.entities)) return;
  const ids = new Set();
  let roots = 0;
  for (const entity of asset.entities) {
    const id = entity.sourceEntityId ?? 0;
    if (ids.has(id)) error(path, `duplicate Game Object sourceEntityId ${id}`);
    ids.add(id);
    if ((entity.parentSourceEntityId ?? -1) === -1) roots++;
    if (Object.hasOwn(entity.entityIndex || {}, 'layerIndex')) error(path, 'Game Object definition contains entityIndex.layerIndex');
    if (Object.hasOwn(entity, 'LayerComponent')) error(path, 'Game Object definition contains LayerComponent');
  }
  const root = asset.entities.find(entity => (entity.sourceEntityId ?? 0) === asset.rootSourceEntityId);
  if (!root || roots !== 1 || (root.parentSourceEntityId ?? -1) !== -1 || root.gameObject == null) {
    error(path, 'definition must have one marked root matching rootSourceEntityId');
  } else if ((root.transform?.x ?? 0) !== 0 || (root.transform?.y ?? 0) !== 0 || (root.entityIndex?.zIndex ?? 0) !== 0) {
    error(path, 'definition root must have x=y=0 and local zIndex=0');
  }
  for (const entity of asset.entities) {
    const parent = entity.parentSourceEntityId ?? -1;
    if (parent !== -1 && !ids.has(parent)) {
      error(path, `missing parentSourceEntityId ${parent}`);
    }
  }
}
function validateExport(root) {
  const projectPath = join(root, 'project.json');
  const project = readJson(projectPath);
  check('project/1.schema.json', project, projectPath);
  if (!project?.scenes) return;
  const optional = [
    ['animations.json', 'animations/unversioned.schema.json'],
    ['tileset-profiles.json', 'tileset-profiles/3.schema.json'],
  ];
  for (const [file, schema] of optional) {
    const path = join(root, file);
    if (existsSync(path)) check(schema, readJson(path), path);
  }
  const tileAnimations = loadTileAnimations(root);
  const sceneDir = project.scenesDir || 'scenes';
  const atlasDir = project.atlasesDir || 'atlases';
  for (const [key, meta] of Object.entries(project.scenes)) {
    if (!meta?.file || !meta.file.trim()) { error(key, 'scene file is missing'); continue; }
    const normalizedFile = basename(meta.file.replaceAll('\\', '/'));
    const scenePath = safe(root, join(sceneDir, normalizedFile));
    if (!scenePath) continue;
    const dependencies = validateScene(readJson(scenePath), scenePath);
    const tag = basename(normalizedFile, extname(normalizedFile));
    const atlas = safe(root, join(atlasDir, tag + '.atlas'));
    const regions = atlas ? atlasPages(atlas) : new Set();
    const available = meta.runtimeAvailability || {};
    // Only layer cells can denote either a static tile or a logical animation.
    const animationIds = new Set(Array.isArray(available.tiledAnimations) ? available.tiledAnimations : []);
    for (const id of dependencies.tileIds) {
      if (tileAnimations.has(id)) animationIds.add(id);
      else dependencies.assetIds.add(id);
    }
    for (const id of animationIds) {
      const animation = tileAnimations.get(id);
      if (!animation) {
        error(scenePath, `unknown Tiled animation ${id} in runtimeAvailability.tiledAnimations`);
        continue;
      }
      const { baseTileAssetId, frameAssetIds } = animation;
      if (Number.isInteger(baseTileAssetId) && baseTileAssetId > 0 && !regions.has(baseTileAssetId)) {
        error(scenePath, `Tiled animation ${id} base asset ID ${baseTileAssetId} has no region in ${atlas}`);
      }
      for (const frame of new Set(frameAssetIds)) {
        if (!regions.has(frame)) error(scenePath, `Tiled animation ${id} frame asset ID ${frame} has no region in ${atlas}`);
      }
    }
    for (const id of [...(available.sprites || []), ...(available.tiledTiles || [])]) {
      if (id > 0) dependencies.assetIds.add(id);
    }
    for (const id of available.gameObjects || []) {
      const name = singleAssetName(id, 'gameobjects', '.gameobject');
      if (!name) { error(key, `invalid Game Object ID ${id}`); continue; }
      const file = safe(root, join(project.gameObjectsDir || 'gameobjects', name));
      if (file) {
        const asset = readJson(file);
        validateGameObject(asset, file);
        for (const entity of asset?.entities || []) {
          if (entity.assetRef?.assetId > 0) dependencies.assetIds.add(entity.assetRef.assetId);
        }
      }
    }
    for (const id of dependencies.assetIds) {
      if (!regions.has(id)) error(scenePath, `asset ID ${id} has no region in ${atlas}`);
    }
    for (const effect of new Set([...(available.particles || []), ...dependencies.effects])) {
      const file = safe(root, join(project.effectsDir || 'effects', effect));
      if (file) requiredFile(file, 'declared particle effect');
    }
    if (meta.defaultHudScreenId) {
      const name = singleAssetName(meta.defaultHudScreenId, 'hud', '.hudscreen');
      if (!name) { error(key, `invalid HUD screen ID ${meta.defaultHudScreenId}`); continue; }
      const screenPath = safe(root, join('hud', name));
      if (!screenPath) continue;
      const screen = readJson(screenPath);
      check('hud-screen/1.schema.json', screen, screenPath);
      if (screen?.documentId) {
        const documentPath = safe(root, screen.documentId);
        if (documentPath) check('hud-document/2.schema.json', readJson(documentPath), documentPath);
      }
      const hudAtlas = safe(root, join(atlasDir, 'hud', tag, 'hud.atlas'));
      if (hudAtlas) atlasPages(hudAtlas);
    }
  }
  const gameObjectsDir = safe(root, project.gameObjectsDir || 'gameobjects');
  if (gameObjectsDir && existsSync(gameObjectsDir)) {
    for (const name of readdirSync(gameObjectsDir).filter(name => name.endsWith('.gameobject'))) {
      const file = join(gameObjectsDir, name);
      validateGameObject(readJson(file), file);
    }
  }
}

function testTiledExports(mustReject) {
  const root = mkdtempSync(join(tmpdir(), 'pixscape-tiled-'));
  const animation = { id: 16, baseTileAssetId: 0, frameAssetIds: [13, 14], frameDurationsMs: [100, 100] };
  const registry = join(root, 'tiled-animations.json');
  function run({ tiles = [13, 16], regions = [13, 14], available = {}, animations = [animation] } = {}) {
    const main = { sceneSchemaVersion: 8, file: 'main.json', nextEntityStableId: 2,
      nextPhysicsShapeId: 1, runtimeAvailability: available };
    writeFileSync(join(root, 'project.json'), JSON.stringify({
      projectFileName: 'tiled', scenesDir: '.', atlasesDir: '.', scenes: { main },
    }));
    writeFileSync(join(root, 'main.json'), JSON.stringify({
      metadata: { version: 1 }, componentIdentifiers: { 'games.pixscape.runtime.component.TiledLayerComponent': 'map' },
      archetypes: { 1: ['map'] }, entities: { 0: { archetype: 1, components: {
        map: { tileAssetIds: { items: [...tiles, 99], size: tiles.length } },
      } } },
    }));
    writeFileSync(join(root, 'main.atlas'), regions.map(id => `tile__a${id}\n  index: -1\n`).join(''));
    if (animations === null) rmSync(registry, { force: true });
    else writeFileSync(registry, JSON.stringify({ version: '1', animations }));
    validateExport(root);
  }
  try {
    run(); // Logical ID 16 has no region. Only the two frames are packed.
    run({ animations: [{ ...animation, frameDurationsMs: [2147483646, 1] }] });
    run({ animations: [{ id: 16, frameAssetIds: [13], frameDurationsMs: [100] }] });
    run({ tiles: [13], regions: [13] }); // Another scene uses the animation.
    run({ tiles: [16], animations: [animation, { ...animation, id: 14, frameAssetIds: [17, 18] }] });
    run({ tiles: [], available: { tiledAnimations: [16] }, animations: [{ ...animation, baseTileAssetId: 13 }] });
    run({ animations: null, regions: [13, 16] }); // Without a registry, 16 is static.
    mustReject('missing frame despite logical region', () => run({ regions: [13, 16] }), 'animation 16 frame asset ID 14');
    mustReject('missing base tile', () => run({ animations: [{ ...animation, baseTileAssetId: 15 }] }),
      'animation 16 base asset ID 15');
    for (const baseTileAssetId of ['bad', '13', -1, 0.5, true, null, [], {}, 2147483648]) {
      mustReject('invalid base tile ' + JSON.stringify(baseTileAssetId),
        () => run({ animations: [{ ...animation, baseTileAssetId }] }), '/baseTileAssetId');
    }
    mustReject('total duration overflow', () => run({
      tiles: [13], animations: [{ ...animation, frameDurationsMs: [2147483647, 1] }],
    }), 'animation 16 total duration');
    mustReject('available animation missing frame', () => run({
      tiles: [], available: { tiledAnimations: [16] }, regions: [13],
    }), 'animation 16 frame asset ID 14');
    mustReject('unknown declared animation', () => run({
      tiles: [], available: { tiledAnimations: [16] }, regions: [16], animations: null,
    }), 'unknown Tiled animation 16');
    mustReject('missing static tile', () => run({ tiles: [15] }), 'asset ID 15 has no region');
    for (const key of ['sprites', 'tiledTiles']) {
      mustReject(key + ' still requires a region', () => run({ available: { [key]: [16] } }), 'asset ID 16 has no region');
    }
    mustReject('invalid animation availability', () => run({ available: { tiledAnimations: 16 } }));
    mustReject('empty animation', () => run({ animations: [{ id: 16, frameAssetIds: [], frameDurationsMs: [] }] }),
      'requires at least one frame');
    mustReject('missing duration', () => run({ animations: [{ ...animation, frameDurationsMs: [100] }] }),
      'one duration per frame');
    mustReject('ambiguous animation ID', () => run({ animations: [animation, animation] }), 'duplicate Tiled animation ID 16');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

function invalidSelfTest() {
  let cases = 0;
  function mustReject(label, run, expected) {
    const before = failures.length;
    run();
    if (failures.length === before) throw new Error(`Invalid fixture was accepted: ${label}`);
    if (expected && !failures.slice(before).some(message => message.includes(expected))) {
      throw new Error(`Unexpected diagnostic for ${label}: ${failures.slice(before).join(', ')}`);
    }
    failures.length = before;
    cases++;
  }
  testTiledExports(mustReject);
  for (const key of ['sceneAtlasMinFilter', 'sceneAtlasMagFilter', 'hudAtlasMinFilter', 'hudAtlasMagFilter']) {
    for (const value of ['Nearest', 'Linear']) {
      check('project/1.schema.json', { projectFileName: 'x', scenes: {}, [key]: value }, key);
    }
    for (const value of [null, 1, true, [], {}, 'linear', 'Nearest ', 'MipMap', '']) {
      mustReject(key + '=' + JSON.stringify(value), () => check('project/1.schema.json',
        { projectFileName: 'x', scenes: {}, [key]: value }, key));
    }
  }
  mustReject('wrong project version', () => check('project/1.schema.json',
    { projectFileName: 'x', version: '2', scenes: {} }, 'invalid project'));
  mustReject('project 1 with old scene format', () => check('project/1.schema.json',
    { projectFileName: 'x', version: '1', scenes: { main: { sceneSchemaVersion: 7, file: 'main.json',
      nextEntityStableId: 1, nextPhysicsShapeId: 1 } } }, 'old scene version'));
  check('project/1.schema.json', { projectFileName: 'x', version: '1', scenes: {
    main: { sceneSchemaVersion: 8, file: 'main.json', nextEntityStableId: 1, nextPhysicsShapeId: 1 }
  } }, 'current project');
  const lighting = 'components/8.schema.json#/$defs/SurfaceLightingComponent';
  for (const settings of [{}, { surface: 'SPRITE' }, { surface: 'GROUND', altitude: -0.5 }]) {
    check(lighting, settings, 'lighting surface');
  }
  for (const mode of [null, 'ground', 'WALL', 0]) {
    mustReject('invalid lighting surface', () => check(lighting, { surface: mode }, 'invalid surface'));
  }
  for (const inclinationDeg of [-91, 91, null, '0', Infinity]) {
    mustReject('invalid cone inclination', () => check('components/8.schema.json#/$defs/ConeLightComponent',
      { inclinationDeg }, 'invalid cone'));
  }
  for (const inclinationDeg of [-90, 0, 90]) {
    check('components/8.schema.json#/$defs/ConeLightComponent', { inclinationDeg }, 'cone inclination');
  }
  for (const omitted of ['uniformX', 'uniformY']) {
    const constraints = { uniformX: false, uniformY: false };
    delete constraints[omitted];
    mustReject(`HUD 2 missing ${omitted}`, () => check('hud-document/2.schema.json',
      { schemaVersion: 2, root: { id: 'root', kind: 'TABLE', table: {
        rows: [{ cells: [{ constraints }] }] } } }, 'invalid HUD cell'));
  }
  check('hud-document/2.schema.json', { schemaVersion: 2, root: { id: 'root', kind: 'TABLE',
    table: { rows: [{ cells: [{ constraints: { uniformX: false, uniformY: true } }] }] } } }, 'HUD cell');
  const surface = { xyz: [0,0,0, 1,0,0, 0,1,0], uv: [0,0, 1,0, 0,1],
    normals: [0,0,1, 0,0,1, 0,0,1], triangles: [0,1,2] };
  for (const description of [{ assetId: 1, rounded: {} }, { assetId: 1, geometry: surface },
    { assetId: 1, geometry: null, rounded: { profileXY: [-1,0,-1,-.5,-.5,-1,0,-1] } }]) {
    check('components/8.schema.json#/$defs/TiledLayerComponent',
      { lightingDescriptions: [description] }, 'tile lighting');
  }
  for (const description of [{ assetId: 1 }, { assetId: 1, rounded: null },
    { assetId: 1, geometry: surface, rounded: {} }, { assetId: 1, rounded: { radiusCells: 0 } },
    { assetId: 1, rounded: { profileXY: [-1,0,0,-1] } }]) {
    mustReject('invalid tile lighting description', () => check('components/8.schema.json#/$defs/TiledLayerComponent',
      { lightingDescriptions: [description] }, 'invalid tile lighting'));
  }
  mustReject('removed footprint collision source even when false', () => check('common/2.schema.json#/$defs/physicsShape',
    { physicsShapeId: 1, geometry: { shapeType: 0 }, useSpatialFootprint: false }, 'invalid shape'));
  mustReject('manual collision without independent geometry', () => check('common/2.schema.json#/$defs/physicsShape',
    { physicsShapeId: 1, spatialBlockId: 0, geometry: null }, 'invalid shape'));
  for (const dimension of ['width', 'height']) {
    for (const invalid of [0, -1, NaN, Infinity]) {
      mustReject(`configured zone ${dimension}=${invalid}`, () => check('common/2.schema.json#/$defs/actorRectangle',
        { width: 1, height: 1, [dimension]: invalid }, 'invalid configured zone'));
    }
  }
  check('common/2.schema.json#/$defs/actorRectangle', {}, 'default full-image zone');
  check('common/2.schema.json#/$defs/actorRectangle',
    { x: 2, y: 2, width: .5, height: .5 }, 'positive zone outside image');
  mustReject('obsolete Layer.type', () => check('components/8.schema.json#/$defs/LayerComponent',
    { type: 0 }, 'invalid Layer'));
  mustReject('null primitive transform scale', () => check('components/8.schema.json#/$defs/TransformComponent',
    { scaleX: null }, 'invalid transform'));
  mustReject('NaN outside physics parallax', () => check('components/8.schema.json#/$defs/TransformComponent',
    { x: 'NaN' }, 'invalid transform'));
  mustReject('IntArray encoded as a plain array', () => check('components/8.schema.json#/$defs/AnimationComponent',
    { animationAssetIds: [1] }, 'invalid animation'));
  mustReject('unresolved alias', () => validateScene({ metadata: { version: 1 },
    componentIdentifiers: {}, archetypes: { 1: ['missing'] },
    entities: { 0: { archetype: 1, components: {} } } }, 'invalid scene'));
  const identifiers = {
    'games.pixscape.runtime.component.LayerComponent': 'layer',
    'games.pixscape.runtime.component.EntityIndexComponent': 'index',
  };
  mustReject('archetype-only Layer/content conflict', () => validateScene({
    metadata: { version: 1 }, componentIdentifiers: identifiers,
    archetypes: { 1: ['layer', 'index'] }, entities: { 0: { archetype: 1, components: {} } },
  }, 'invalid scene'));
  mustReject('Game Object root placement', () => validateGameObject({ schemaVersion: 7,
    rootSourceEntityId: 1, entities: [{ sourceEntityId: 1, parentSourceEntityId: -1,
      transform: { x: 5, y: 0, scaleX: 1, scaleY: 1 }, entityIndex: { zIndex: 0 },
      gameObject: {} }] }, 'invalid Game Object'));
  for (const value of [{type: 'LIST'}, {type: 'LIST', listValues: null},
    {type: 'LIST', listValues: [null]}, {type: 'LIST', listValues: [{type: 'UNKNOWN'}]},
    {type: 'ENUM'}, {type: 'ENUM', enumDefinition: {name:'E', storageType:'FLOAT'}},
    {type:'ENUM', enumDefinition:{name:'E',choices:['a','a']}},
    {type:'ENUM', enumDefinition:{name:'E',flags:true,choices:['a,b']}}]) {
    mustReject('invalid list or enum', () => check('common/2.schema.json#/$defs/propertyValue', value, 'invalid property'));
  }
  check('common/2.schema.json#/$defs/propertyValue', {type:'LIST',listValues:[]}, 'empty list');
  check('common/2.schema.json#/$defs/propertyValue', {type:'LIST',listValues:[
    {stringValue:'7'}, {type:'INTEGER',integerValue:7}, {type:'FLOAT',floatValue:16777217},
    {type:'LIST',listValues:[{type:'ENUM',enumDefinition:{name:'E',choices:['a']},stringValue:'a'}]}
  ]}, 'mixed nested list');
  console.log(`Rejected ${cases} representative invalid fixtures.`);
}

const args = process.argv.slice(2);
if (args.includes('--self-test')) invalidSelfTest();
else for (const raw of args) validateExport(resolve(raw));
if (args.length === 0) {
  console.log(`Compiled ${schemas.size} Draft 2020-12 schemas with local references.`);
} else if (!args.includes('--self-test')) {
  console.log(`Compiled ${schemas.size} schemas; validated ${checked} documents and component payloads.`);
}
if (failures.length) {
  for (const failure of failures) console.error(failure);
  process.exitCode = 1;
}
