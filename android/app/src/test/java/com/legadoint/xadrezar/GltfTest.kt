package com.legadoint.xadrezar

import org.junit.Assert.assertTrue
import org.junit.Test

class GltfTest {
    private fun load(name: String): Gltf {
        val bytes = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()
        return Gltf.parse(bytes)
    }

    private fun finite(g: Gltf) {
        for (p in g.prims) for (x in p.outPos) assertTrue("posição inválida", x.isFinite())
    }

    @Test fun modelos() {
        for (n in listOf("CesiumMan.glb", "Fox.glb", "FoxQuant.glb", "BoxAnimated.glb", "DamagedHelmet.glb")) {
            val t0 = System.nanoTime()
            val g = load(n)
            val ms = (System.nanoTime() - t0) / 1e6
            val b = g.bounds
            println("MODELO $n: prims=${g.prims.size} tris=${g.triangles} verts=${g.vertices} imgs=${g.images.size} anims=${g.animations.map { it.name + ":" + it.duration }} skins=${g.skins.size} parse=${"%.0f".format(ms)}ms")
            println("  caixa parada: x ${b[0]}..${b[3]} y ${b[1]}..${b[4]} z ${b[2]}..${b[5]}")
            finite(g)
            for (m in g.materials) println("  material: cor=${m.color.toList()} tex=${m.image} metal=${m.metallic} aspereza=${m.roughness} mr=${m.mrImage} normal=${m.normalImage} occ=${m.occImage} emissivo=${m.emissive.toList()} emTex=${m.emissiveImage}")
            for (a in g.animations.indices) {
                val t1 = System.nanoTime()
                for (k in 0 until 30) g.pose(a, k / 30f * g.animations[a].duration)
                val per = (System.nanoTime() - t1) / 30 / 1e6
                finite(g)
                var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                for (p in g.prims) for (v in 0 until p.outPos.size / 3) { y0 = minOf(y0, p.outPos[v * 3 + 1]); y1 = maxOf(y1, p.outPos[v * 3 + 1]) }
                println("  anim $a: pose ${"%.2f".format(per)}ms, altura ${y0}..${y1}")
            }
        }
    }
}
