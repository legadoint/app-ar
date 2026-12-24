package com.legadoint.xadrezar

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Leitor de glTF 2.0 (.glb, ou .gltf com dados embutidos), sem depender do Android.
 * Lê malhas, cor e textura base, hierarquia de nós, esqueleto (skin) e animações.
 * O esqueleto é aplicado na CPU, a cada quadro.
 */
class Gltf private constructor(json: JSONObject, private val bin: ByteBuffer?) {

    class Unsupported(msg: String) : Exception(msg)

    class Material(
        val color: FloatArray, val image: Int, val alphaMask: Float, val blend: Boolean,
        val metallic: Float = 1f, val roughness: Float = 1f, val mrImage: Int = -1,
        val normalImage: Int = -1, val normalScale: Float = 1f,
        val occImage: Int = -1, val occStrength: Float = 1f,
        val emissive: FloatArray = floatArrayOf(0f, 0f, 0f), val emissiveImage: Int = -1,
        val doubleSided: Boolean = false
    )

    class Prim(
        val pos: FloatArray, val nor: FloatArray, val uv: FloatArray?,
        val joints: IntArray?, val weights: FloatArray?, val idx: IntArray,
        val material: Int, val node: Int, val skin: Int
    ) {
        /** Posições e normais já com pose (o que vai para a placa de vídeo). */
        val outPos = pos.copyOf()
        val outNor = nor.copyOf()
    }

    class Node(
        val children: IntArray, val mesh: Int, val skin: Int,
        val t: FloatArray, val r: FloatArray, val s: FloatArray, val matrix: FloatArray?
    )

    class Skin(val joints: IntArray, val ibm: FloatArray)

    class Channel(val node: Int, val path: String, val times: FloatArray, val values: FloatArray, val step: Boolean, val cubic: Boolean)

    class Animation(val name: String, val channels: List<Channel>, val duration: Float)

    class Image(val bytes: ByteArray, val mime: String)

    val prims = ArrayList<Prim>()
    val materials = ArrayList<Material>()
    val images = ArrayList<Image>()
    val nodes = ArrayList<Node>()
    val skins = ArrayList<Skin>()
    val animations = ArrayList<Animation>()
    private val roots = ArrayList<Int>()
    private val parent: IntArray

    /** Caixa em volta do modelo parado (x0, y0, z0, x1, y1, z1). */
    val bounds = FloatArray(6)
    val triangles: Int get() = prims.sumOf { it.idx.size / 3 }
    val vertices: Int get() = prims.sumOf { it.pos.size / 3 }

    private val j = json
    private val jm = HashMap<Int, FloatArray>()
    private val buffers = ArrayList<ByteBuffer>()

    // estado da pose
    private val lt: Array<FloatArray>
    private val lr: Array<FloatArray>
    private val ls: Array<FloatArray>
    private val global: Array<FloatArray>

    init {
        val asset = j.optJSONObject("asset")
        val ver = asset?.optString("version", "2.0") ?: "2.0"
        if (!ver.startsWith("2")) throw Unsupported("só glTF 2.0 (este é $ver)")
        val req = j.optJSONArray("extensionsRequired")
        if (req != null) for (i in 0 until req.length()) {
            val e = req.getString(i)
            if (e != "KHR_mesh_quantization" && e != "KHR_texture_transform" && !e.startsWith("KHR_materials_"))
                throw Unsupported("o modelo usa $e, que este app ainda não lê")
        }
        loadBuffers()
        loadImages()
        loadMaterials()
        loadNodes()
        parent = IntArray(nodes.size) { -1 }
        for ((i, n) in nodes.withIndex()) for (c in n.children) if (c in nodes.indices) parent[c] = i
        val scenes = j.optJSONArray("scenes")
        val sc = j.optInt("scene", 0)
        val sceneNodes = scenes?.optJSONObject(sc)?.optJSONArray("nodes")
        if (sceneNodes != null) for (i in 0 until sceneNodes.length()) roots.add(sceneNodes.getInt(i))
        else for (i in nodes.indices) if (parent[i] < 0) roots.add(i)
        loadSkins()
        lt = Array(nodes.size) { nodes[it].t.copyOf() }
        lr = Array(nodes.size) { nodes[it].r.copyOf() }
        ls = Array(nodes.size) { nodes[it].s.copyOf() }
        global = Array(nodes.size) { identity() }
        loadMeshes()
        loadAnimations()
        if (prims.isEmpty()) throw Unsupported("o arquivo não tem nenhuma malha para mostrar")
        pose(-1, 0f)
        computeBounds()
    }

    /* ---------- leitura do arquivo ---------- */

    private fun loadBuffers() {
        val arr = j.optJSONArray("buffers") ?: return
        for (i in 0 until arr.length()) {
            val b = arr.getJSONObject(i)
            val uri = b.optString("uri", "")
            val buf = when {
                uri.isEmpty() -> bin ?: throw Unsupported("faltam os dados binários do modelo")
                uri.startsWith("data:") -> ByteBuffer.wrap(java.util.Base64.getDecoder().decode(uri.substringAfter(",")))
                else -> throw Unsupported("o .gltf aponta para outro arquivo ($uri). Mande o modelo em .glb")
            }
            buffers.add(buf.order(ByteOrder.LITTLE_ENDIAN))
        }
    }

    private fun viewBytes(viewIdx: Int): ByteArray {
        val v = j.getJSONArray("bufferViews").getJSONObject(viewIdx)
        val buf = buffers[v.getInt("buffer")]
        val off = v.optInt("byteOffset", 0); val len = v.getInt("byteLength")
        val out = ByteArray(len)
        val d = buf.duplicate(); d.position(off); d.get(out)
        return out
    }

    private fun loadImages() {
        val arr = j.optJSONArray("images") ?: return
        for (i in 0 until arr.length()) {
            val im = arr.getJSONObject(i)
            try {
                val bytes = when {
                    im.has("bufferView") -> viewBytes(im.getInt("bufferView"))
                    im.optString("uri").startsWith("data:") -> java.util.Base64.getDecoder().decode(im.getString("uri").substringAfter(","))
                    else -> ByteArray(0)
                }
                images.add(Image(bytes, im.optString("mimeType", "")))
            } catch (e: Exception) { images.add(Image(ByteArray(0), "")) }
        }
    }

    private fun loadMaterials() {
        val tex = j.optJSONArray("textures")
        fun img(info: JSONObject?): Int {
            val ti = info?.optInt("index", -1) ?: -1
            if (ti < 0 || tex == null || ti >= tex.length()) return -1
            val t = tex.getJSONObject(ti)
            var im = t.optInt("source", -1)
            if (im < 0) {
                val ext = t.optJSONObject("extensions")
                if (ext != null) for (k in ext.keys()) { val s = ext.optJSONObject(k)?.optInt("source", -1) ?: -1; if (s >= 0) im = s }
            }
            return im
        }
        val arr = j.optJSONArray("materials") ?: return
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val pbr = m.optJSONObject("pbrMetallicRoughness")
            val c = floatArrayOf(1f, 1f, 1f, 1f)
            pbr?.optJSONArray("baseColorFactor")?.let { a -> for (k in 0 until min(4, a.length())) c[k] = a.getDouble(k).toFloat() }
            val e = floatArrayOf(0f, 0f, 0f)
            m.optJSONArray("emissiveFactor")?.let { a -> for (k in 0 until min(3, a.length())) e[k] = a.getDouble(k).toFloat() }
            m.optJSONObject("extensions")?.optJSONObject("KHR_materials_emissive_strength")?.let { x ->
                val st = x.optDouble("emissiveStrength", 1.0).toFloat(); for (k in 0 until 3) e[k] *= st
            }
            val nt = m.optJSONObject("normalTexture"); val ot = m.optJSONObject("occlusionTexture")
            val mode = m.optString("alphaMode", "OPAQUE")
            materials.add(Material(
                c, img(pbr?.optJSONObject("baseColorTexture")),
                if (mode == "MASK") m.optDouble("alphaCutoff", 0.5).toFloat() else -1f, mode == "BLEND",
                (pbr?.optDouble("metallicFactor", 1.0) ?: 1.0).toFloat(), (pbr?.optDouble("roughnessFactor", 1.0) ?: 1.0).toFloat(),
                img(pbr?.optJSONObject("metallicRoughnessTexture")),
                img(nt), (nt?.optDouble("scale", 1.0) ?: 1.0).toFloat(),
                img(ot), (ot?.optDouble("strength", 1.0) ?: 1.0).toFloat(),
                e, img(m.optJSONObject("emissiveTexture")), m.optBoolean("doubleSided", false)
            ))
        }
    }

    private fun farr(o: JSONObject, k: String, def: FloatArray): FloatArray {
        val a = o.optJSONArray(k) ?: return def.copyOf()
        return FloatArray(def.size) { if (it < a.length()) a.getDouble(it).toFloat() else def[it] }
    }

    private fun loadNodes() {
        val arr = j.optJSONArray("nodes") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val n = arr.getJSONObject(i)
            val ch = n.optJSONArray("children")
            val children = IntArray(ch?.length() ?: 0) { ch!!.getInt(it) }
            val m = n.optJSONArray("matrix")
            nodes.add(Node(
                children, n.optInt("mesh", -1), n.optInt("skin", -1),
                farr(n, "translation", floatArrayOf(0f, 0f, 0f)), farr(n, "rotation", floatArrayOf(0f, 0f, 0f, 1f)),
                farr(n, "scale", floatArrayOf(1f, 1f, 1f)),
                if (m != null && m.length() == 16) FloatArray(16) { m.getDouble(it).toFloat() } else null
            ))
        }
    }

    private fun loadSkins() {
        val arr = j.optJSONArray("skins") ?: return
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val ja = s.getJSONArray("joints")
            val joints = IntArray(ja.length()) { ja.getInt(it) }
            val ibm = if (s.has("inverseBindMatrices")) readFloats(s.getInt("inverseBindMatrices"))
            else FloatArray(16 * joints.size).also { for (k in joints.indices) identity().copyInto(it, k * 16) }
            skins.add(Skin(joints, ibm))
        }
    }

    private fun loadMeshes() {
        val meshes = j.optJSONArray("meshes") ?: return
        // percorre os nós da cena para saber onde cada malha aparece
        val seen = HashSet<Int>()
        fun walk(n: Int) {
            if (n !in nodes.indices || !seen.add(n)) return
            val node = nodes[n]
            if (node.mesh in 0 until meshes.length()) {
                val ps = meshes.getJSONObject(node.mesh).optJSONArray("primitives") ?: JSONArray()
                for (k in 0 until ps.length()) addPrim(ps.getJSONObject(k), n, node.skin)
            }
            for (c in node.children) walk(c)
        }
        for (r in roots) walk(r)
    }

    private fun addPrim(p: JSONObject, node: Int, skin: Int) {
        val mode = p.optInt("mode", 4)
        if (mode != 4) return   // só triângulos
        val at = p.getJSONObject("attributes")
        if (!at.has("POSITION")) return
        val pos = readFloats(at.getInt("POSITION"))
        val nv = pos.size / 3
        val idx = if (p.has("indices")) readInts(p.getInt("indices")) else IntArray(nv) { it }
        val nor = if (at.has("NORMAL")) readFloats(at.getInt("NORMAL")) else computeNormals(pos, idx)
        val uv = if (at.has("TEXCOORD_0")) readFloats(at.getInt("TEXCOORD_0")) else null
        var joints: IntArray? = null; var weights: FloatArray? = null
        if (skin in skins.indices && at.has("JOINTS_0") && at.has("WEIGHTS_0")) {
            joints = readInts(at.getInt("JOINTS_0"))
            weights = readFloats(at.getInt("WEIGHTS_0"))
            // normaliza os pesos
            for (v in 0 until nv) {
                var s = 0f
                for (k in 0 until 4) s += weights[v * 4 + k]
                if (s > 1e-6f) for (k in 0 until 4) weights[v * 4 + k] /= s
            }
        }
        if (nor.size != pos.size) return
        prims.add(Prim(pos, nor, uv, joints, weights, idx, p.optInt("material", -1), node, if (joints != null) skin else -1))
    }

    private fun loadAnimations() {
        val arr = j.optJSONArray("animations") ?: return
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            val samplers = a.getJSONArray("samplers")
            val chs = a.getJSONArray("channels")
            val list = ArrayList<Channel>()
            var dur = 0f
            for (k in 0 until chs.length()) {
                val c = chs.getJSONObject(k)
                val tgt = c.getJSONObject("target")
                val node = tgt.optInt("node", -1); val path = tgt.optString("path")
                if (node !in nodes.indices || path !in setOf("translation", "rotation", "scale")) continue
                val s = samplers.getJSONObject(c.getInt("sampler"))
                val times = readFloats(s.getInt("input"))
                val values = readFloats(s.getInt("output"))
                val interp = s.optString("interpolation", "LINEAR")
                if (times.isEmpty()) continue
                dur = max(dur, times.last())
                list.add(Channel(node, path, times, values, interp == "STEP", interp == "CUBICSPLINE"))
            }
            if (list.isNotEmpty()) animations.add(Animation(a.optString("name", "").ifBlank { "Animação ${animations.size + 1}" }, list, max(dur, 0.01f)))
        }
    }

    /* ---------- acessores ---------- */

    private fun comps(type: String) = when (type) {
        "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; "MAT2" -> 4; "MAT3" -> 9; "MAT4" -> 16; else -> 1
    }

    private fun csize(ct: Int) = when (ct) { 5120, 5121 -> 1; 5122, 5123 -> 2; else -> 4 }

    private inline fun readRaw(accIdx: Int, put: (Int, Double) -> Unit): Int {
        val a = j.getJSONArray("accessors").getJSONObject(accIdx)
        val count = a.getInt("count"); val nc = comps(a.getString("type")); val ct = a.getInt("componentType")
        val norm = a.optBoolean("normalized", false)
        if (!a.has("bufferView")) { for (i in 0 until count * nc) put(i, 0.0); return count * nc }
        val v = j.getJSONArray("bufferViews").getJSONObject(a.getInt("bufferView"))
        val buf = buffers[v.getInt("buffer")]
        val base = v.optInt("byteOffset", 0) + a.optInt("byteOffset", 0)
        val cs = csize(ct)
        val stride = v.optInt("byteStride", 0).let { if (it > 0) it else cs * nc }
        if (a.has("sparse")) throw Unsupported("o modelo usa dados esparsos, que este app ainda não lê")
        for (i in 0 until count) for (c in 0 until nc) {
            val o = base + i * stride + c * cs
            val x: Double = when (ct) {
                5120 -> buf.get(o).toDouble().let { if (norm) max(it / 127.0, -1.0) else it }
                5121 -> (buf.get(o).toInt() and 0xff).toDouble().let { if (norm) it / 255.0 else it }
                5122 -> buf.getShort(o).toDouble().let { if (norm) max(it / 32767.0, -1.0) else it }
                5123 -> (buf.getShort(o).toInt() and 0xffff).toDouble().let { if (norm) it / 65535.0 else it }
                5125 -> (buf.getInt(o).toLong() and 0xffffffffL).toDouble()
                else -> buf.getFloat(o).toDouble()
            }
            put(i * nc + c, x)
        }
        return count * nc
    }

    private fun accLen(accIdx: Int): Int {
        val a = j.getJSONArray("accessors").getJSONObject(accIdx)
        return a.getInt("count") * comps(a.getString("type"))
    }

    fun readFloats(accIdx: Int): FloatArray { val out = FloatArray(accLen(accIdx)); readRaw(accIdx) { i, x -> out[i] = x.toFloat() }; return out }
    fun readInts(accIdx: Int): IntArray { val out = IntArray(accLen(accIdx)); readRaw(accIdx) { i, x -> out[i] = x.toInt() }; return out }

    private fun computeNormals(pos: FloatArray, idx: IntArray): FloatArray {
        val n = FloatArray(pos.size)
        var t = 0
        while (t + 2 < idx.size) {
            val a = idx[t] * 3; val b = idx[t + 1] * 3; val c = idx[t + 2] * 3
            if (a + 2 < pos.size && b + 2 < pos.size && c + 2 < pos.size) {
                val ux = pos[b] - pos[a]; val uy = pos[b + 1] - pos[a + 1]; val uz = pos[b + 2] - pos[a + 2]
                val vx = pos[c] - pos[a]; val vy = pos[c + 1] - pos[a + 1]; val vz = pos[c + 2] - pos[a + 2]
                val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
                for (k in intArrayOf(a, b, c)) { n[k] += nx; n[k + 1] += ny; n[k + 2] += nz }
            }
            t += 3
        }
        for (i in 0 until n.size / 3) {
            val l = sqrt(n[i * 3] * n[i * 3] + n[i * 3 + 1] * n[i * 3 + 1] + n[i * 3 + 2] * n[i * 3 + 2])
            if (l > 1e-12f) { n[i * 3] /= l; n[i * 3 + 1] /= l; n[i * 3 + 2] /= l } else n[i * 3 + 1] = 1f
        }
        return n
    }

    /* ---------- pose e animação ---------- */

    /** Aplica a animação [anim] no tempo [time] (segundos). anim = -1 deixa o modelo parado. */
    fun pose(anim: Int, time: Float) {
        for (i in nodes.indices) { nodes[i].t.copyInto(lt[i]); nodes[i].r.copyInto(lr[i]); nodes[i].s.copyInto(ls[i]) }
        if (anim in animations.indices) {
            val a = animations[anim]
            val tt = if (a.duration > 0) time % a.duration else 0f
            for (c in a.channels) sample(c, tt, when (c.path) { "translation" -> lt[c.node]; "rotation" -> lr[c.node]; else -> ls[c.node] })
        }
        val done = BooleanArray(nodes.size)
        fun g(i: Int): FloatArray {
            if (done[i]) return global[i]
            val n = nodes[i]
            val local = n.matrix ?: trs(lt[i], lr[i], ls[i])
            val p = parent[i]
            if (p >= 0) mul(g(p), local, global[i]) else local.copyInto(global[i])
            done[i] = true
            return global[i]
        }
        for (i in nodes.indices) g(i)
        skinAll()
    }

    private fun sample(c: Channel, t: Float, out: FloatArray) {
        val n = out.size
        val ts = c.times
        val k = ts.size
        val stride = if (c.cubic) n * 3 else n
        val off = if (c.cubic) n else 0
        if (t <= ts[0] || k == 1) { for (q in 0 until n) out[q] = c.values[off + q]; return }
        if (t >= ts[k - 1]) { for (q in 0 until n) out[q] = c.values[(k - 1) * stride + off + q]; return }
        var lo = 0; var hi = k - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (ts[m] <= t) lo = m else hi = m }
        val f = if (c.step) 0f else (t - ts[lo]) / max(ts[hi] - ts[lo], 1e-6f)
        val a = lo * stride + off; val b = hi * stride + off
        if (n == 4) {
            // rotação: interpolação esférica simples (nlerp), escolhendo o lado mais curto
            var d = 0f
            for (q in 0 until 4) d += c.values[a + q] * c.values[b + q]
            val sgn = if (d < 0) -1f else 1f
            var l = 0f
            for (q in 0 until 4) { out[q] = c.values[a + q] * (1 - f) + sgn * c.values[b + q] * f; l += out[q] * out[q] }
            l = sqrt(l); if (l > 1e-9f) for (q in 0 until 4) out[q] /= l
        } else for (q in 0 until n) out[q] = c.values[a + q] * (1 - f) + c.values[b + q] * f
    }

    private fun skinAll() {
        for (p in prims) {
            val g = global[p.node]
            if (p.skin < 0 || p.joints == null || p.weights == null) {
                transformInto(g, p.pos, p.nor, p.outPos, p.outNor)
                continue
            }
            val sk = skins[p.skin]
            val mats = jm.getOrPut(p.skin) { FloatArray(16 * sk.joints.size) }
            val tmp = FloatArray(16)
            for (k in sk.joints.indices) {
                val ji = sk.joints[k]
                if (ji !in nodes.indices) { identity().copyInto(mats, k * 16); continue }
                mulOff(global[ji], sk.ibm, k * 16, tmp)
                tmp.copyInto(mats, k * 16)
            }
            val js = p.joints; val ws = p.weights
            val pos = p.pos; val nor = p.nor; val op = p.outPos; val on = p.outNor
            val nj = sk.joints.size
            for (v in 0 until pos.size / 3) {
                val x = pos[v * 3]; val y = pos[v * 3 + 1]; val z = pos[v * 3 + 2]
                val nx = nor[v * 3]; val ny = nor[v * 3 + 1]; val nz = nor[v * 3 + 2]
                var px = 0f; var py = 0f; var pz = 0f; var qx = 0f; var qy = 0f; var qz = 0f
                for (q in 0 until 4) {
                    val w = ws[v * 4 + q]; if (w == 0f) continue
                    val jj = js[v * 4 + q]; if (jj < 0 || jj >= nj) continue
                    val o = jj * 16
                    px += w * (mats[o] * x + mats[o + 4] * y + mats[o + 8] * z + mats[o + 12])
                    py += w * (mats[o + 1] * x + mats[o + 5] * y + mats[o + 9] * z + mats[o + 13])
                    pz += w * (mats[o + 2] * x + mats[o + 6] * y + mats[o + 10] * z + mats[o + 14])
                    qx += w * (mats[o] * nx + mats[o + 4] * ny + mats[o + 8] * nz)
                    qy += w * (mats[o + 1] * nx + mats[o + 5] * ny + mats[o + 9] * nz)
                    qz += w * (mats[o + 2] * nx + mats[o + 6] * ny + mats[o + 10] * nz)
                }
                op[v * 3] = px; op[v * 3 + 1] = py; op[v * 3 + 2] = pz
                val l = sqrt(qx * qx + qy * qy + qz * qz)
                if (l > 1e-9f) { on[v * 3] = qx / l; on[v * 3 + 1] = qy / l; on[v * 3 + 2] = qz / l }
            }
        }
    }

    private fun transformInto(m: FloatArray, pos: FloatArray, nor: FloatArray, op: FloatArray, on: FloatArray) {
        for (v in 0 until pos.size / 3) {
            val x = pos[v * 3]; val y = pos[v * 3 + 1]; val z = pos[v * 3 + 2]
            op[v * 3] = m[0] * x + m[4] * y + m[8] * z + m[12]
            op[v * 3 + 1] = m[1] * x + m[5] * y + m[9] * z + m[13]
            op[v * 3 + 2] = m[2] * x + m[6] * y + m[10] * z + m[14]
            val nx = nor[v * 3]; val ny = nor[v * 3 + 1]; val nz = nor[v * 3 + 2]
            val qx = m[0] * nx + m[4] * ny + m[8] * nz
            val qy = m[1] * nx + m[5] * ny + m[9] * nz
            val qz = m[2] * nx + m[6] * ny + m[10] * nz
            val l = sqrt(qx * qx + qy * qy + qz * qz)
            if (l > 1e-9f) { on[v * 3] = qx / l; on[v * 3 + 1] = qy / l; on[v * 3 + 2] = qz / l }
        }
    }

    private fun computeBounds() {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var z0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE; var z1 = -Float.MAX_VALUE
        for (p in prims) {
            val a = p.outPos
            for (v in 0 until a.size / 3) {
                x0 = min(x0, a[v * 3]); y0 = min(y0, a[v * 3 + 1]); z0 = min(z0, a[v * 3 + 2])
                x1 = max(x1, a[v * 3]); y1 = max(y1, a[v * 3 + 1]); z1 = max(z1, a[v * 3 + 2])
            }
        }
        if (x0 > x1) { x0 = -.5f; y0 = 0f; z0 = -.5f; x1 = .5f; y1 = 1f; z1 = .5f }
        bounds[0] = x0; bounds[1] = y0; bounds[2] = z0; bounds[3] = x1; bounds[4] = y1; bounds[5] = z1
    }

    companion object {
        fun parse(data: ByteArray): Gltf {
            if (data.size >= 12 && data[0] == 'g'.code.toByte() && data[1] == 'l'.code.toByte() && data[2] == 'T'.code.toByte() && data[3] == 'F'.code.toByte()) {
                val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val version = b.getInt(4)
                if (version != 2) throw Unsupported("só GLB versão 2")
                var off = 12
                var json: String? = null; var bin: ByteBuffer? = null
                while (off + 8 <= data.size) {
                    val len = b.getInt(off); val type = b.getInt(off + 4)
                    if (len < 0 || off + 8 + len > data.size) break
                    if (type == 0x4E4F534A) json = String(data, off + 8, len, Charsets.UTF_8)
                    else if (type == 0x004E4942) bin = ByteBuffer.wrap(data, off + 8, len).slice().order(ByteOrder.LITTLE_ENDIAN)
                    off += 8 + len
                }
                if (json == null) throw Unsupported("GLB sem a parte de texto")
                return Gltf(JSONObject(json), bin)
            }
            val text = String(data, Charsets.UTF_8).trimStart()
            if (!text.startsWith("{")) throw Unsupported("não parece um arquivo glTF ou GLB")
            return Gltf(JSONObject(text), null)
        }

        fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

        /** Matriz (coluna a coluna) de translação, rotação (quatérnio x,y,z,w) e escala. */
        fun trs(t: FloatArray, q: FloatArray, s: FloatArray): FloatArray {
            val x = q[0]; val y = q[1]; val z = q[2]; val w = q[3]
            val xx = x * x; val yy = y * y; val zz = z * z
            val xy = x * y; val xz = x * z; val yz = y * z; val wx = w * x; val wy = w * y; val wz = w * z
            return floatArrayOf(
                (1 - 2 * (yy + zz)) * s[0], (2 * (xy + wz)) * s[0], (2 * (xz - wy)) * s[0], 0f,
                (2 * (xy - wz)) * s[1], (1 - 2 * (xx + zz)) * s[1], (2 * (yz + wx)) * s[1], 0f,
                (2 * (xz + wy)) * s[2], (2 * (yz - wx)) * s[2], (1 - 2 * (xx + yy)) * s[2], 0f,
                t[0], t[1], t[2], 1f
            )
        }

        fun mul(a: FloatArray, b: FloatArray, out: FloatArray) = mulOff(a, b, 0, out)

        /** out = a * b[bo .. bo+16], tudo coluna a coluna. */
        fun mulOff(a: FloatArray, b: FloatArray, bo: Int, out: FloatArray) {
            val r = FloatArray(16)
            for (c in 0 until 4) for (rr in 0 until 4) {
                var s = 0f
                for (k in 0 until 4) s += a[k * 4 + rr] * b[bo + c * 4 + k]
                r[c * 4 + rr] = s
            }
            r.copyInto(out)
        }
    }
}
