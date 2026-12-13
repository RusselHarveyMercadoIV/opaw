// Run with node --test android/tests/portrait.test.cjs. No SDK or GPU needed.
const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const read = file => fs.readFileSync(path.join(__dirname, '../app/src', file))

test('the existing demo rig faces forward and fits Home during idle, affection and resize', async () => {
  const bundle = read('main/assets/pet-view/view.js').toString()
  const html = read('main/assets/pet-view/index.html').toString()
  assert.match(bundle, /window\.drawPortrait\(/)
  // The external service supplies a bundled viewer. Replace its browser entry point
  // in memory so we can measure real skinned vertices instead of rasterizing them.
  const entry = 'K_().catch(Y_)'
  assert.ok(bundle.includes(entry), 'Update the test adapter after rebundling the viewer')
  const context = vm.createContext({
    console, document: { getElementById: () => ({}) }, window: {}, self: {},
    AbortController, TextDecoder, URL, Blob, performance, fetch, Request, Headers, ProgressEvent: class {},
  })
  vm.runInContext(bundle.replace(entry,
    'Ld();window.Rig=Pd.PetRig;window.Vector=k;window.load=x=>new Va().parseAsync(x,"")'), context)
  const start = html.indexOf('function drawPortrait')
  vm.runInContext(html.slice(start, html.indexOf('</script>', start)), context)
  const { Rig, Vector, load } = context.window

  // Skip texture decoding only. Keep geometry, bone weights and joint transforms intact.
  const bytes = read('debug/assets/pet-view/demo.glb')
  const end = 20 + bytes.readUInt32LE(12)
  const json = JSON.parse(bytes.subarray(20, end))
  delete json.images
  delete json.textures
  delete json.materials
  for (const mesh of json.meshes) for (const primitive of mesh.primitives) delete primitive.material
  bytes.fill(32, 20, end)
  bytes.write(JSON.stringify(json), 20)
  context.bytes = bytes
  const model = await load(vm.runInContext('new Uint8Array(bytes).buffer', context))
  const rig = new Rig(model.scene)
  const canvas = {}
  const angle = 0.26 // PetRenderer camera pitch
  const renderer = {
    cam: { up: new Vector(0, 1, 0), quaternion: { x: -Math.sin(angle / 2), y: 0, z: 0, w: Math.cos(angle / 2) } },
    draw(pet, surface, width, height, scale, baseline) {
      pet.root.updateMatrixWorld(true)
      const joint = name => pet.root.getObjectByName(name).getWorldPosition(new Vector())
      assert.ok(pet.s.sitK > 0.9, "Hela should stay seated")
      assert.ok(joint('Head').z > joint('Hips').z)
      const point = new Vector()
      let min = Infinity, max = -Infinity
      pet.root.traverse(mesh => {
        if (!mesh.isSkinnedMesh || mesh.material === pet.mats.outline) return
        for (let i = 0; i < mesh.geometry.attributes.position.count; i++) {
          mesh.getVertexPosition(i, point).applyMatrix4(mesh.matrixWorld)
          const y = height * baseline - scale * (point.y * Math.cos(angle) - point.z * Math.sin(angle))
          assert.ok(Math.abs(point.x * scale) < width / 2)
          min = Math.min(min, y)
          max = Math.max(max, y)
        }
      })
      assert.ok(min > 0 && max < height && max - min > height * 0.8)
    },
  }
  let time = 0
  for (const [clientWidth, clientHeight] of [[320, 220], [390, 440], [430, 560], [700, 720]]) {
    for (let frame = 0; frame < 48; frame++) {
      context.window.lovedUntil = frame >= 12 && frame < 32 ? Infinity : 0
      time += 1 / 30
      context.drawPortrait(rig, renderer, canvas, { clientWidth, clientHeight }, { night: frame > 30 }, time)
    }
  }
})
