// 3D viewer for scans made with Building Scanner 3D.
//
// It shows one GLB file: the scanned surface plus the scene description stored inside it
// (areas, flat surfaces, recognised items). The same page runs inside the Android app
// (in a WebView, loaded with ?embedded=1&scan=<folder>) and in any desktop browser.
//
// Other code can drive it through window.BSViewer (highlight, focus, clearHighlight).

import * as THREE from 'three';
import { OrbitControls } from 'three/addons/controls/OrbitControls.js';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { unzipSync } from 'fflate';

const $ = (id) => document.getElementById(id);
const params = new URLSearchParams(location.search);
const bridge = window.AndroidBridge || null;
const embedded = params.has('embedded') || !!bridge;

const CATEGORY = {
  door: { name: 'Doors', color: '#4da3ff' },
  window: { name: 'Windows', color: '#5fd4e8' },
  stairs: { name: 'Stairs', color: '#ff8f3d' },
  gate: { name: 'Gates', color: '#9c8cff' },
  balcony: { name: 'Balconies', color: '#f06fb4' },
  roof: { name: 'Roof', color: '#c98a5b' },
  open_space: { name: 'Open space', color: '#5ccf7a' },
  fixture: { name: 'Fixtures', color: '#ffd24d' },
  outlet: { name: 'Wall plugs', color: '#ff5d5d' },
  switch: { name: 'Switches', color: '#ff9c9c' },
  duct: { name: 'Ducts & vents', color: '#b0bec5' },
  furniture: { name: 'Furniture', color: '#c58af9' },
  appliance: { name: 'Appliances', color: '#7ee0c3' },
  other: { name: 'Other', color: '#e0e0e0' },
};

const SURFACE = {
  floor: { name: 'Floor', color: '#3fbf6f' },
  ground: { name: 'Ground', color: '#7fae4a' },
  ceiling: { name: 'Ceiling', color: '#e8c94a' },
  wall: { name: 'Wall', color: '#4d8dff' },
  surface: { name: 'Surface', color: '#b08cff' },
  stair_step: { name: 'Stair step', color: '#ff8f3d' },
};

const ACCENT = new THREE.Color('#ffc233');
const EYE_HEIGHT = 1.6;

// ---------------------------------------------------------------- three.js setup

const canvas = $('view');
const renderer = new THREE.WebGLRenderer({ canvas, antialias: true });
renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
renderer.localClippingEnabled = true;

const world = new THREE.Scene();
world.background = new THREE.Color('#14171c');
world.add(new THREE.HemisphereLight(0xffffff, 0x556070, 2.2));
const sun = new THREE.DirectionalLight(0xffffff, 1.2);
sun.position.set(3, 8, 5);
world.add(sun);

const camera = new THREE.PerspectiveCamera(60, 1, 0.05, 1000);
const orbit = new OrbitControls(camera, canvas);
orbit.enableDamping = true;
orbit.dampingFactor = 0.12;
orbit.screenSpacePanning = true;

// Everything above this height is hidden when "Cut" is on, to look into rooms from above.
const cutPlane = new THREE.Plane(new THREE.Vector3(0, -1, 0), 1e6);

const state = {
  scan: null,
  bounds: new THREE.Box3(),
  mesh: null,
  colourMaterial: null,
  shadeMaterial: null,
  surfaces: new THREE.Group(),
  items: new THREE.Group(),
  markers: new Map(), // object id -> { data, group, box, label, pick }
  planes: new Map(), // surface id -> { data, mesh, outline }
  hidden: new Set(), // categories switched off
  highlighted: [],
  view: 'orbit',
  cutOn: false,
  shade: false,
  yaw: 0,
  pitch: 0,
  move: new THREE.Vector2(),
  keys: new Set(),
  fly: null,
};
world.add(state.surfaces, state.items);

function resize() {
  const w = window.innerWidth;
  const h = window.innerHeight;
  renderer.setSize(w, h, false);
  camera.aspect = w / Math.max(h, 1);
  camera.updateProjectionMatrix();
}
window.addEventListener('resize', resize);
resize();

// ---------------------------------------------------------------- loading

function showStatus(text) {
  $('status').textContent = text;
  $('status').hidden = !text;
}

function fail(message) {
  showStatus(message);
  if (!embedded) $('drop').hidden = false;
  if (bridge && bridge.onViewerError) bridge.onViewerError(String(message));
}

async function loadUrl(url) {
  $('drop').hidden = true;
  showStatus('Loading the scan…');
  try {
    const response = await fetch(url);
    if (!response.ok) throw new Error('HTTP ' + response.status);
    await loadBuffer(await response.arrayBuffer());
  } catch (e) {
    fail('Could not load the scan (' + e.message + ').');
  }
}

async function loadFile(file) {
  $('drop').hidden = true;
  showStatus('Opening ' + file.name + '…');
  try {
    let buffer = await file.arrayBuffer();
    if (/\.zip$/i.test(file.name)) {
      const entries = unzipSync(new Uint8Array(buffer), { filter: (f) => /(^|\/)model\.glb$/i.test(f.name) });
      const name = Object.keys(entries)[0];
      if (!name) throw new Error('no model.glb in this zip');
      const bytes = entries[name];
      buffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
    }
    await loadBuffer(buffer);
  } catch (e) {
    fail('Could not open this file (' + e.message + ').');
  }
}

function loadBuffer(buffer) {
  return new Promise((resolve, reject) => {
    new GLTFLoader().parse(buffer, '', (gltf) => {
      try {
        showScan(gltf);
        resolve();
      } catch (e) {
        reject(e);
      }
    }, (e) => reject(e instanceof Error ? e : new Error('not a valid GLB file')));
  });
}

function showScan(gltf) {
  clearScan();
  const sceneDef = gltf.parser.json.scenes && gltf.parser.json.scenes[0];
  const scan = (sceneDef && sceneDef.extras && sceneDef.extras.buildingScan) || null;
  state.scan = scan;

  state.colourMaterial = new THREE.MeshBasicMaterial({ vertexColors: true, side: THREE.FrontSide, clippingPlanes: [cutPlane] });
  state.shadeMaterial = new THREE.MeshLambertMaterial({ color: 0xd9dde3, side: THREE.FrontSide, clippingPlanes: [cutPlane] });

  let mesh = null;
  gltf.scene.traverse((o) => { if (o.isMesh && !mesh) mesh = o; });
  if (mesh) {
    mesh.geometry.computeBoundingBox();
    if (!mesh.geometry.getAttribute('color')) state.shade = true;
    mesh.material = state.shade ? state.shadeMaterial : state.colourMaterial;
    if (state.shade) mesh.geometry.computeVertexNormals();
    mesh.matrixAutoUpdate = false;
    world.add(mesh);
    state.mesh = mesh;
    state.bounds.copy(mesh.geometry.boundingBox);
  } else if (scan && scan.bounds) {
    state.bounds.set(new THREE.Vector3(...scan.bounds.min), new THREE.Vector3(...scan.bounds.max));
  } else {
    state.bounds.set(new THREE.Vector3(-1, 0, -1), new THREE.Vector3(1, 2, 1));
  }

  if (scan) {
    for (const p of scan.planes || []) addSurface(p);
    for (const o of scan.objects || []) addItem(o);
  }
  buildChips();

  $('title').textContent = scan ? scan.name : '';
  $('top').hidden = false;
  $('bar').hidden = false;
  showStatus('');
  setView('orbit', true);
  if (bridge && bridge.onViewerReady) bridge.onViewerReady();
}

function clearScan() {
  if (state.mesh) {
    world.remove(state.mesh);
    state.mesh.geometry.dispose();
  }
  state.mesh = null;
  state.surfaces.clear();
  state.items.clear();
  state.markers.clear();
  state.planes.clear();
  state.hidden.clear();
  state.highlighted = [];
  $('card').hidden = true;
}

// ---------------------------------------------------------------- surfaces and items

function addSurface(p) {
  const style = SURFACE[p.kind] || SURFACE.surface;
  const pts = p.polygon.map((v) => new THREE.Vector3(v[0], v[1], v[2]));
  if (pts.length < 3) return;
  const centre = new THREE.Vector3(...p.center);
  // Lift the overlay a centimetre off the scanned surface so the two do not flicker.
  const lift = new THREE.Vector3(...p.normal).multiplyScalar(0.012);
  const positions = [];
  for (let i = 0; i < pts.length; i++) {
    const a = pts[i];
    const b = pts[(i + 1) % pts.length];
    positions.push(centre.x, centre.y, centre.z, a.x, a.y, a.z, b.x, b.y, b.z);
  }
  const geometry = new THREE.BufferGeometry();
  geometry.setAttribute('position', new THREE.Float32BufferAttribute(positions, 3));
  const material = new THREE.MeshBasicMaterial({
    color: style.color, transparent: true, opacity: 0.16, side: THREE.DoubleSide,
    depthWrite: false, clippingPlanes: [cutPlane],
  });
  const mesh = new THREE.Mesh(geometry, material);
  mesh.position.copy(lift);
  mesh.userData = { surfaceId: p.id };

  const outline = new THREE.LineLoop(
    new THREE.BufferGeometry().setFromPoints(pts),
    new THREE.LineBasicMaterial({ color: style.color, transparent: true, opacity: 0.85, clippingPlanes: [cutPlane] }),
  );
  outline.position.copy(lift);
  state.surfaces.add(mesh, outline);
  state.planes.set(p.id, { data: p, mesh, outline, color: new THREE.Color(style.color) });
}

function labelSprite(text, color) {
  const pad = 14;
  const font = '600 30px system-ui, -apple-system, "Segoe UI", Roboto, sans-serif';
  const probe = document.createElement('canvas').getContext('2d');
  probe.font = font;
  const width = Math.ceil(probe.measureText(text).width) + pad * 2 + 30;
  const height = 52;
  const c = document.createElement('canvas');
  c.width = width;
  c.height = height;
  const g = c.getContext('2d');
  g.fillStyle = 'rgba(20, 23, 28, 0.88)';
  g.beginPath();
  g.roundRect(0, 0, width, height, 26);
  g.fill();
  g.fillStyle = color;
  g.beginPath();
  g.arc(pad + 10, height / 2, 9, 0, Math.PI * 2);
  g.fill();
  g.font = font;
  g.fillStyle = '#ffffff';
  g.textBaseline = 'middle';
  g.fillText(text, pad + 28, height / 2 + 1);
  const texture = new THREE.CanvasTexture(c);
  texture.colorSpace = THREE.SRGBColorSpace;
  const sprite = new THREE.Sprite(new THREE.SpriteMaterial({
    map: texture, depthTest: false, depthWrite: false, sizeAttenuation: false, transparent: true,
  }));
  const scale = 0.032;
  sprite.scale.set(scale * width / height, scale, 1);
  sprite.userData.baseScale = sprite.scale.clone();
  sprite.renderOrder = 10;
  return sprite;
}

function addItem(o) {
  const style = CATEGORY[o.category] || CATEGORY.other;
  const group = new THREE.Group();
  group.position.set(o.center[0], o.center[1], o.center[2]);
  const size = new THREE.Vector3(
    Math.max(o.size[0], 0.06), Math.max(o.size[1], 0.06), Math.max(o.size[2], 0.06),
  );
  const boxGeometry = new THREE.BoxGeometry(size.x, size.y, size.z);
  const box = new THREE.LineSegments(
    new THREE.EdgesGeometry(boxGeometry),
    new THREE.LineBasicMaterial({ color: style.color, depthTest: false, transparent: true, opacity: 0.95 }),
  );
  box.renderOrder = 9;
  // Things on a wall face along the wall's normal.
  if (o.normal) box.rotation.y = Math.atan2(o.normal[0], o.normal[2]);

  // An invisible, slightly larger solid for tapping.
  const pick = new THREE.Mesh(
    new THREE.BoxGeometry(Math.max(size.x, 0.25), Math.max(size.y, 0.25), Math.max(size.z, 0.25)),
    new THREE.MeshBasicMaterial({ transparent: true, opacity: 0, depthWrite: false }),
  );
  pick.rotation.copy(box.rotation);
  pick.userData = { itemId: o.id };

  const label = labelSprite(o.label, style.color);
  label.position.set(0, size.y / 2 + 0.12, 0);
  label.userData.itemId = o.id;

  group.add(box, pick, label);
  state.items.add(group);
  state.markers.set(o.id, { data: o, group, box, label, pick, color: new THREE.Color(style.color) });
}

function buildChips() {
  const chips = $('chips');
  chips.textContent = '';
  const counts = new Map();
  for (const { data } of state.markers.values()) counts.set(data.category, (counts.get(data.category) || 0) + 1);
  for (const key of Object.keys(CATEGORY)) {
    if (!counts.has(key)) continue;
    const b = document.createElement('button');
    const dot = document.createElement('span');
    dot.className = 'dot';
    dot.style.background = CATEGORY[key].color;
    b.append(dot, `${CATEGORY[key].name} ${counts.get(key)}`);
    b.addEventListener('click', () => {
      if (state.hidden.has(key)) state.hidden.delete(key); else state.hidden.add(key);
      b.classList.toggle('off', state.hidden.has(key));
      applyVisibility();
    });
    b.dataset.category = key;
    chips.append(b);
  }
}

function applyVisibility() {
  for (const m of state.markers.values()) m.group.visible = !state.hidden.has(m.data.category);
}

// ---------------------------------------------------------------- views

function floorY() {
  const storeys = (state.scan && state.scan.storeys) || [];
  return storeys.length ? storeys[0].floorY : state.bounds.min.y;
}

function setView(view, instant) {
  state.view = view;
  document.querySelectorAll('#bar [data-view]').forEach((b) => b.classList.toggle('on', b.dataset.view === view));
  const centre = state.bounds.getCenter(new THREE.Vector3());
  const size = state.bounds.getSize(new THREE.Vector3());
  const radius = Math.max(size.length() / 2, 0.5);
  $('stick').hidden = view !== 'walk';
  orbit.enabled = view !== 'walk';
  const side = view === 'walk' ? THREE.DoubleSide : THREE.FrontSide;
  if (state.colourMaterial) { state.colourMaterial.side = side; state.shadeMaterial.side = side; }

  if (view === 'orbit') {
    if (!instant) setCut(false);
    orbit.minPolarAngle = 0;
    orbit.maxPolarAngle = Math.PI;
    const dir = new THREE.Vector3(0.9, 0.85, 1).normalize();
    flyTo(centre.clone().addScaledVector(dir, radius * 1.9), centre, instant);
  } else if (view === 'top') {
    // Looking straight down with the ceilings cut away gives a floor plan.
    const storeys = (state.scan && state.scan.storeys) || [];
    const ceiling = storeys.length && storeys[0].ceilingY != null ? storeys[0].ceilingY : floorY() + 2.4;
    setCut(true, Math.min(ceiling - 0.3, state.bounds.max.y - 0.05));
    const height = Math.max(size.x, size.z) * 1.15 + size.y;
    flyTo(new THREE.Vector3(centre.x, state.bounds.max.y + height, centre.z + 0.001), new THREE.Vector3(centre.x, floorY(), centre.z), instant);
  } else {
    setCut(false);
    const target = orbit.target.clone();
    if (!state.bounds.containsPoint(new THREE.Vector3(target.x, centre.y, target.z))) target.copy(centre);
    const look = new THREE.Vector3();
    camera.getWorldDirection(look);
    state.yaw = Math.atan2(-look.x, -look.z);
    state.pitch = 0;
    state.fly = null;
    camera.position.set(target.x, floorY() + EYE_HEIGHT, target.z);
    applyWalkRotation();
  }
}

function applyWalkRotation() {
  camera.rotation.set(state.pitch, state.yaw, 0, 'YXZ');
}

// Moves the camera smoothly to a new standpoint.
function flyTo(position, target, instant) {
  if (instant) {
    camera.position.copy(position);
    orbit.target.copy(target);
    orbit.update();
    state.fly = null;
    return;
  }
  state.fly = {
    fromPosition: camera.position.clone(), toPosition: position.clone(),
    fromTarget: orbit.target.clone(), toTarget: target.clone(),
    start: performance.now(), duration: 650,
  };
}

function setCut(on, y) {
  state.cutOn = on;
  $('toggleCut').classList.toggle('on', on);
  $('section').hidden = !on;
  const min = state.bounds.min.y;
  const max = state.bounds.max.y + 0.02;
  if (y == null) y = min + (max - min) * ($('cut').value / 1000);
  y = Math.min(Math.max(y, min), max);
  $('cut').value = String(Math.round(((y - min) / Math.max(max - min, 1e-6)) * 1000));
  $('cutValue').textContent = (y - floorY()).toFixed(2) + ' m';
  cutPlane.constant = on ? y : 1e6;
}

// ---------------------------------------------------------------- highlight and details

function resetHighlight() {
  for (const id of state.highlighted) {
    const m = state.markers.get(id);
    if (m) {
      m.box.material.color.copy(m.color);
      m.label.scale.copy(m.label.userData.baseScale);
    }
    const p = state.planes.get(id);
    if (p) {
      p.mesh.material.color.copy(p.color);
      p.mesh.material.opacity = 0.16;
      p.outline.material.color.copy(p.color);
    }
  }
  state.highlighted = [];
}

function highlight(ids, move = true) {
  resetHighlight();
  const box = new THREE.Box3();
  for (const id of ids || []) {
    const m = state.markers.get(id);
    if (m) {
      m.box.material.color.copy(ACCENT);
      m.label.scale.copy(m.label.userData.baseScale).multiplyScalar(1.35);
      // Make sure a highlighted item is not filtered out.
      state.hidden.delete(m.data.category);
      box.expandByObject(m.pick);
      state.highlighted.push(id);
    }
    const p = state.planes.get(id);
    if (p) {
      p.mesh.material.color.copy(ACCENT);
      p.mesh.material.opacity = 0.5;
      p.outline.material.color.copy(ACCENT);
      box.expandByObject(p.outline);
      state.highlighted.push(id);
    }
  }
  if (!state.highlighted.length) return 0;
  document.querySelectorAll('#chips button').forEach((b) => b.classList.toggle('off', state.hidden.has(b.dataset.category)));
  applyVisibility();
  if (state.highlighted.some((id) => state.markers.has(id))) setLayer('toggleObjects', state.items, true);
  if (state.highlighted.some((id) => state.planes.has(id))) setLayer('toggleSurfaces', state.surfaces, true);

  if (move) {
    if (state.view === 'walk') setView('orbit', true);
    const centre = box.getCenter(new THREE.Vector3());
    const radius = Math.max(box.getSize(new THREE.Vector3()).length() / 2, 0.6);
    const dir = camera.position.clone().sub(orbit.target);
    if (dir.lengthSq() < 1e-6) dir.set(0.9, 0.85, 1);
    dir.normalize();
    // Keep a little above the horizon so the item is seen from inside the room, not through the floor.
    if (dir.y < 0.25) dir.setY(0.45).normalize();
    flyTo(centre.clone().addScaledVector(dir, radius * 2.6 + 1.2), centre, false);
  }
  return state.highlighted.length;
}

function metres(v) {
  return v.toFixed(2) + ' m';
}

function row(table, name, value) {
  if (value == null || value === '') return;
  const tr = table.insertRow();
  tr.insertCell().textContent = name;
  tr.insertCell().textContent = value;
}

function areaName(id) {
  const a = ((state.scan && state.scan.areas) || []).find((x) => x.id === id);
  return a ? a.name : null;
}

function showCard(title, subtitle, fill) {
  const body = $('cardBody');
  body.textContent = '';
  const h = document.createElement('h2');
  h.textContent = title;
  const sub = document.createElement('div');
  sub.className = 'sub';
  sub.textContent = subtitle;
  const table = document.createElement('table');
  fill(table);
  body.append(h, sub, table);
  $('card').hidden = false;
}

function showItem(id) {
  const m = state.markers.get(id);
  if (!m) return;
  const o = m.data;
  const style = CATEGORY[o.category] || CATEGORY.other;
  showCard(o.label, style.name, (t) => {
    row(t, 'Area', areaName(o.areaId));
    row(t, 'Size', `${metres(o.size[0])} wide, ${metres(o.size[1])} tall`);
    row(t, 'Above floor', metres(Math.max(0, o.center[1] - floorY())));
    for (const [k, v] of Object.entries(o.attributes || {})) row(t, k.replace(/_/g, ' '), v);
    row(t, 'Seen in', `${o.observations} photo${o.observations === 1 ? '' : 's'}`);
    row(t, 'Confidence', Math.round(o.confidence * 100) + '%');
    row(t, 'Id', o.id);
  });
}

function showSurface(id) {
  const p = state.planes.get(id);
  if (!p) return;
  const d = p.data;
  const style = SURFACE[d.kind] || SURFACE.surface;
  showCard(style.name, areaName(d.areaId) || 'Surface', (t) => {
    row(t, 'Area', `${d.area.toFixed(1)} m² (${(d.area * 10.7639).toFixed(0)} sq ft)`);
    row(t, d.kind === 'wall' ? 'Length' : 'Longest side', metres(d.width));
    row(t, d.kind === 'wall' ? 'Height' : 'Shortest side', metres(d.height));
    row(t, 'Id', d.id);
  });
}

const raycaster = new THREE.Raycaster();

function pickAt(clientX, clientY) {
  const rect = canvas.getBoundingClientRect();
  const ndc = new THREE.Vector2(((clientX - rect.left) / rect.width) * 2 - 1, -((clientY - rect.top) / rect.height) * 2 + 1);
  raycaster.setFromCamera(ndc, camera);
  if (state.items.visible) {
    const targets = [];
    for (const m of state.markers.values()) if (m.group.visible) targets.push(m.pick, m.label);
    const hit = raycaster.intersectObjects(targets, false)[0];
    if (hit) {
      const id = hit.object.userData.itemId;
      highlight([id], false);
      showItem(id);
      if (bridge && bridge.onObjectSelected) bridge.onObjectSelected(id);
      return;
    }
  }
  if (state.surfaces.visible) {
    const targets = [];
    for (const p of state.planes.values()) targets.push(p.mesh);
    const hit = raycaster.intersectObjects(targets, false).find((h) => !state.cutOn || h.point.y <= cutPlane.constant);
    if (hit) {
      const id = hit.object.userData.surfaceId;
      highlight([id], false);
      showSurface(id);
      return;
    }
  }
  resetHighlight();
  $('card').hidden = true;
}

// ---------------------------------------------------------------- input

let down = null;
canvas.addEventListener('pointerdown', (e) => {
  down = { x: e.clientX, y: e.clientY, t: performance.now(), id: e.pointerId, lastX: e.clientX, lastY: e.clientY };
  state.fly = null;
});
canvas.addEventListener('pointermove', (e) => {
  if (!down || e.pointerId !== down.id || state.view !== 'walk') return;
  // In walk mode dragging turns the head.
  state.yaw -= (e.clientX - down.lastX) * 0.005;
  state.pitch = Math.max(-1.4, Math.min(1.4, state.pitch - (e.clientY - down.lastY) * 0.005));
  down.lastX = e.clientX;
  down.lastY = e.clientY;
  applyWalkRotation();
});
canvas.addEventListener('pointerup', (e) => {
  if (!down || e.pointerId !== down.id) return;
  const moved = Math.hypot(e.clientX - down.x, e.clientY - down.y);
  const quick = performance.now() - down.t < 450;
  down = null;
  if (moved < 7 && quick) pickAt(e.clientX, e.clientY);
});
canvas.addEventListener('pointercancel', () => { down = null; });

// On-screen stick for walking.
const stick = $('stick');
const knob = $('knob');
let stickPointer = null;
function stickMove(e) {
  const r = stick.getBoundingClientRect();
  const dx = (e.clientX - (r.left + r.width / 2)) / (r.width / 2);
  const dy = (e.clientY - (r.top + r.height / 2)) / (r.height / 2);
  const len = Math.hypot(dx, dy);
  const k = len > 1 ? 1 / len : 1;
  state.move.set(dx * k, dy * k);
  knob.style.transform = `translate(${dx * k * 33}px, ${dy * k * 33}px)`;
}
stick.addEventListener('pointerdown', (e) => { stickPointer = e.pointerId; stick.setPointerCapture(e.pointerId); stickMove(e); });
stick.addEventListener('pointermove', (e) => { if (e.pointerId === stickPointer) stickMove(e); });
function stickEnd(e) {
  if (e.pointerId !== stickPointer) return;
  stickPointer = null;
  state.move.set(0, 0);
  knob.style.transform = '';
}
stick.addEventListener('pointerup', stickEnd);
stick.addEventListener('pointercancel', stickEnd);

window.addEventListener('keydown', (e) => state.keys.add(e.key.toLowerCase()));
window.addEventListener('keyup', (e) => state.keys.delete(e.key.toLowerCase()));

function setLayer(buttonId, group, on) {
  group.visible = on;
  $(buttonId).classList.toggle('on', on);
}

document.querySelectorAll('#bar [data-view]').forEach((b) => b.addEventListener('click', () => setView(b.dataset.view, false)));
$('toggleSurfaces').addEventListener('click', () => setLayer('toggleSurfaces', state.surfaces, !state.surfaces.visible));
$('toggleObjects').addEventListener('click', () => setLayer('toggleObjects', state.items, !state.items.visible));
$('toggleCut').addEventListener('click', () => setCut(!state.cutOn));
$('cut').addEventListener('input', () => setCut(true));
$('toggleShade').addEventListener('click', () => {
  if (!state.mesh) return;
  state.shade = !state.shade;
  $('toggleShade').classList.toggle('on', state.shade);
  if (state.shade && !state.mesh.geometry.getAttribute('normal')) state.mesh.geometry.computeVertexNormals();
  state.mesh.material = state.shade ? state.shadeMaterial : state.colourMaterial;
});
$('cardClose').addEventListener('click', () => { $('card').hidden = true; resetHighlight(); });

// ---------------------------------------------------------------- frame loop

let last = performance.now();
function frame(now) {
  const dt = Math.min((now - last) / 1000, 0.1);
  last = now;

  if (state.fly) {
    const f = state.fly;
    let k = Math.min((now - f.start) / f.duration, 1);
    k = k * k * (3 - 2 * k);
    camera.position.lerpVectors(f.fromPosition, f.toPosition, k);
    orbit.target.lerpVectors(f.fromTarget, f.toTarget, k);
    if (k >= 1) state.fly = null;
  }

  if (state.view === 'walk') {
    let forward = -state.move.y;
    let strafe = state.move.x;
    if (state.keys.has('w') || state.keys.has('arrowup')) forward += 1;
    if (state.keys.has('s') || state.keys.has('arrowdown')) forward -= 1;
    if (state.keys.has('d')) strafe += 1;
    if (state.keys.has('a')) strafe -= 1;
    if (state.keys.has('arrowleft')) { state.yaw += dt * 1.6; applyWalkRotation(); }
    if (state.keys.has('arrowright')) { state.yaw -= dt * 1.6; applyWalkRotation(); }
    if (forward || strafe) {
      const speed = 1.6 * dt;
      const sin = Math.sin(state.yaw);
      const cos = Math.cos(state.yaw);
      camera.position.x += (-sin * forward + cos * strafe) * speed;
      camera.position.z += (-cos * forward - sin * strafe) * speed;
    }
  } else {
    orbit.update();
  }
  renderer.render(world, camera);
  requestAnimationFrame(frame);
}
requestAnimationFrame(frame);

// ---------------------------------------------------------------- start

window.BSViewer = {
  /** Highlights objects or surfaces by id and moves the camera to them. Returns how many were found. */
  highlight: (ids) => highlight(ids, true),
  /** Highlights one object and shows its details. */
  focus: (id) => { const n = highlight([id], true); if (n) { if (state.markers.has(id)) showItem(id); else showSurface(id); } return n; },
  clearHighlight: () => { resetHighlight(); $('card').hidden = true; },
  setView: (view) => setView(view, false),
};

if (params.get('glb')) {
  loadUrl(params.get('glb'));
} else if (params.get('scan')) {
  loadUrl(params.get('scan').replace(/\/?$/, '/') + 'model.glb');
} else {
  $('drop').hidden = false;
  $('file').addEventListener('change', (e) => { if (e.target.files[0]) loadFile(e.target.files[0]); });
  window.addEventListener('dragover', (e) => e.preventDefault());
  window.addEventListener('drop', (e) => {
    e.preventDefault();
    if (e.dataTransfer.files[0]) loadFile(e.dataTransfer.files[0]);
  });
  // The hosted copy of this page ships with a made-up sample room.
  fetch('../sample/model.glb', { method: 'HEAD' }).then((r) => {
    if (!r.ok) return;
    $('sample').hidden = false;
    $('sample').addEventListener('click', () => loadUrl('../sample/model.glb'));
  }).catch(() => {});
}
