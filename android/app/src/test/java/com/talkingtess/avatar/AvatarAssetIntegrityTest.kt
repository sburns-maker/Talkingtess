package com.talkingtess.avatar

import com.talkingtess.avatar.animation.BlendshapeIndex
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Validates the packaged binary 3D GLB avatar asset (assets/models/tess_v2.glb)
 * to guarantee valid glTF 2.0 framing, all 53 Light Stage ARKit morph targets,
 * and all 5 skeletal animation bones (Chest, Neck, Head, LeftEye, RightEye).
 */
class AvatarAssetIntegrityTest {

    @Test
    fun packagedGlbContainsValidGltf2RigAndAll53Blendshapes() {
        val glbFile = File("src/main/assets/models/tess_v2.glb")
        assertTrue("Packaged GLB missing at ${glbFile.absolutePath}", glbFile.isFile)
        assertTrue("GLB should be substantial rigged PBR asset (> 2 MB)", glbFile.length() > 2_000_000L)

        val bytes = glbFile.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        val version = buf.int
        val totalLen = buf.int
        assertEquals("Valid glTF binary magic", 0x46546C67, magic)
        assertEquals("glTF 2.0", 2, version)
        assertEquals("Header length matches file size", bytes.size, totalLen)

        val jsonChunkLen = buf.int
        val jsonChunkType = buf.int
        assertEquals("First chunk must be JSON", 0x4E4F534A, jsonChunkType)
        val jsonText = String(bytes, 20, jsonChunkLen, Charsets.UTF_8)
        val root = JSONObject(jsonText)

        // Verify all 5 skeletal nodes exist
        val nodes = root.getJSONArray("nodes")
        val nodeNames = (0 until nodes.length()).map { nodes.getJSONObject(it).optString("name") }.toSet()
        for (bone in listOf("Chest", "Neck", "Head", "LeftEye", "RightEye")) {
            assertTrue("Missing skeleton bone '$bone' in tess_v2.glb", bone in nodeNames)
        }

        // Verify HeadMesh exposes all 53 canonical ARKit blendshapes
        val meshes = root.getJSONArray("meshes")
        val exportedTargetNames = mutableSetOf<String>()
        for (i in 0 until meshes.length()) {
            val m = meshes.getJSONObject(i)
            val extras = m.optJSONObject("extras") ?: continue
            val tNames = extras.optJSONArray("targetNames") ?: continue
            for (k in 0 until tNames.length()) {
                exportedTargetNames.add(tNames.getString(k))
            }
        }
        assertEquals("Expected 53 exported ARKit morph targets", 53, exportedTargetNames.size)
        for (expected in BlendshapeIndex.NAMES) {
            assertTrue("Missing morph target '$expected' in tess_v2.glb", expected in exportedTargetNames)
        }

        // Verify sunlit bokeh backdrop resource exists
        val backdrop = File("src/main/res/drawable/studio_backdrop.jpg")
        assertTrue("Studio backdrop drawable missing", backdrop.isFile && backdrop.length() > 20_000L)
    }
}
