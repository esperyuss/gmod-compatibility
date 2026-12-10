package com.gmodmodels.source;

import com.gmodmodels.source.vtx.VtxParser;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class VtxParserTest {
    @Test
    void parsesV48MultiStripGroupWithStripsBeforeVertsAndIndices() throws IOException {
        // Layout per StripGroup (2 StripGroupHeader_t = 50 bytes):
        // StripGroup 0 at sg0=0: stripOffset < vertOffset < indexOffset, with vertOffset0 >= 66 (2*33)
        // StripGroup 1 at sg1=25: strips -> verts -> indices after SG 0's data
        byte[] vtxBytes = buildMultiStripGroupV48();

        VtxParser.VtxData parsed = VtxParser.parse(vtxBytes, 48);
        assertEquals(1, parsed.bodyParts().size());
        assertEquals(1, parsed.bodyParts().get(0).models().size());
        assertEquals(1, parsed.bodyParts().get(0).models().get(0).meshes().size());

        VtxParser.VtxMeshTopology mesh = parsed.bodyParts().get(0).models().get(0).meshes().get(0);
        // 3 verts in SG0 (origIds 0,1,2) + 3 verts in SG1 (origIds 3,4,5) = 6 unique vertices, 2 triangles (6 indices)
        assertEquals(6, mesh.origMeshVertIds().length);
        assertEquals(6, mesh.indices().length);
        assertArrayEquals(new int[]{0, 1, 2, 3, 4, 5}, mesh.origMeshVertIds());
        // Source CW (0,1,2) flipped to OpenGL CCW (0,2,1), and (3,4,5) -> (3,5,4)
        assertArrayEquals(new int[]{0, 2, 1, 3, 5, 4}, mesh.indices());
    }

    private static byte[] buildMultiStripGroupV48() {
        ByteWriter w = new ByteWriter();
        // FileHeader_t (36 bytes)
        w.writeInt(7);  // version
        w.writeInt(0);
        w.writeShort((short) 0);
        w.writeShort((short) 0);
        w.writeInt(1);
        w.writeInt(0x1234);
        w.writeInt(1);  // numLODs
        w.writeInt(0);
        w.writeInt(1);  // numBodyParts
        w.writeInt(36); // bodyPartOffset

        // BodyPartHeader_t (8 bytes at 36)
        w.writeInt(1); // numModels
        w.writeInt(8); // modelOffset

        // ModelHeader_t (8 bytes at 44)
        w.writeInt(1); // numLODs
        w.writeInt(8); // lodOffset

        // ModelLODHeader_t (12 bytes at 52)
        w.writeInt(1); // numMeshes
        w.writeInt(12); // meshOffset
        w.writeFloat(0.0f);

        // MeshHeader_t (9 bytes at 64)
        w.writeInt(2); // numStripGroups = 2
        w.writeInt(9); // stripGroupHeaderOffset
        w.writeByte((byte) 0);

        int sgBase = w.position(); // 73
        int sg0 = sgBase;
        int sg1 = sgBase + 25;
        w.writeZeroBytes(50); // 2 * 25-byte StripGroupHeader_t

        // Emit SG0 payload in order: strips FIRST (so stripOffset == 50), then verts (vertOffset >= 77 >= 2*33!), then indices
        int sg0Strips = w.position(); // sg0 + 50
        writeTrilistStrip27(w, 3, 0, 3, 0);
        int sg0Verts = w.position();  // sg0 + 77 (>= 66!)
        writeVertex9(w, 0);
        writeVertex9(w, 1);
        writeVertex9(w, 2);
        int sg0Indices = w.position();
        w.writeShort((short) 0);
        w.writeShort((short) 1);
        w.writeShort((short) 2);

        // Emit SG1 payload in order: strips, verts, indices (relative to sg1!)
        int sg1Strips = w.position();
        writeTrilistStrip27(w, 3, 0, 3, 0);
        int sg1Verts = w.position();
        writeVertex9(w, 3);
        writeVertex9(w, 4);
        writeVertex9(w, 5);
        int sg1Indices = w.position();
        w.writeShort((short) 0);
        w.writeShort((short) 1);
        w.writeShort((short) 2);

        // Patch SG0 header (25 bytes)
        w.patchInt(sg0, 3);
        w.patchInt(sg0 + 4, sg0Verts - sg0);
        w.patchInt(sg0 + 8, 3);
        w.patchInt(sg0 + 12, sg0Indices - sg0);
        w.patchInt(sg0 + 16, 1);
        w.patchInt(sg0 + 20, sg0Strips - sg0);

        // Patch SG1 header (25 bytes)
        w.patchInt(sg1, 3);
        w.patchInt(sg1 + 4, sg1Verts - sg1);
        w.patchInt(sg1 + 8, 3);
        w.patchInt(sg1 + 12, sg1Indices - sg1);
        w.patchInt(sg1 + 16, 1);
        w.patchInt(sg1 + 20, sg1Strips - sg1);

        return w.toByteArray();
    }

    private static void writeTrilistStrip27(ByteWriter w, int numIndices, int indexOffset, int numVerts, int vertOffset) {
        w.writeInt(numIndices);
        w.writeInt(indexOffset);
        w.writeInt(numVerts);
        w.writeInt(vertOffset);
        w.writeShort((short) 1);
        w.writeByte((byte) 0x01); // STRIP_IS_TRILIST
        w.writeInt(0);
        w.writeInt(27);
    }

    private static void writeVertex9(ByteWriter w, int origMeshVertId) {
        w.writeByte((byte) 0);
        w.writeByte((byte) 0);
        w.writeByte((byte) 0);
        w.writeByte((byte) 1);
        w.writeShort((short) origMeshVertId);
        w.writeByte((byte) 0);
        w.writeByte((byte) 0);
        w.writeByte((byte) 0);
    }

    private static final class ByteWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        int position() {
            return out.size();
        }

        void writeZeroBytes(int count) {
            for (int i = 0; i < count; i++) {
                out.write(0);
            }
        }

        void writeByte(byte b) {
            out.write(b & 0xFF);
        }

        void writeShort(short v) {
            out.write(v & 0xFF);
            out.write((v >>> 8) & 0xFF);
        }

        void writeInt(int v) {
            byte[] b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
            out.writeBytes(b);
        }

        void writeFloat(float v) {
            writeInt(Float.floatToRawIntBits(v));
        }

        byte[] patchBuf;

        void patchInt(int at, int v) {
            if (patchBuf == null) {
                patchBuf = out.toByteArray();
            }
            ByteBuffer.wrap(patchBuf).order(ByteOrder.LITTLE_ENDIAN).putInt(at, v);
        }

        byte[] toByteArray() {
            return patchBuf != null ? patchBuf : out.toByteArray();
        }
    }
}
