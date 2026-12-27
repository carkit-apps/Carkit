package dev.ex5.carkit.look;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * The car's 3D model, a glTF as obj2gltf writes it (Carstick's GltfModel.Parse): embedded base64 buffers, one
 * primitive a mesh, float positions, normals and texture coordinates, uint16 (or uint32, uint8) indices. Only read:
 * the painter needs where each texel of the body's paint is on the car.
 */
public final class Gltf {
    public static final class Mesh {
        public String name = "", material = "";
        public int materialIndex = -1;
        public float[] pos = new float[0], nrm = new float[0], uv = new float[0];
        public int[] idx = new int[0];
        public int vertexCount() { return pos.length / 3; }
    }

    public final List<Mesh> meshes = new ArrayList<>();

    @SuppressWarnings("unchecked")
    public static Gltf parse(String text) {
        Object root = LookJson.parse(text);
        if (!(root instanceof Map)) throw new IllegalArgumentException("not a glTF file");
        List<byte[]> buffers = new ArrayList<>();
        for (Object b : need(LookJson.arr(root, "buffers"), "buffers")) {
            String uri = LookJson.str(b, "uri");
            int comma = uri == null ? -1 : uri.indexOf(',');
            if (uri == null || !uri.startsWith("data:") || comma < 0) throw new IllegalArgumentException("the glTF's buffer is not embedded");
            buffers.add(Base64.getDecoder().decode(uri.substring(comma + 1)));
        }
        List<Object> views = need(LookJson.arr(root, "bufferViews"), "bufferViews");
        List<Object> accs = need(LookJson.arr(root, "accessors"), "accessors");
        List<Object> mats = LookJson.arr(root, "materials");
        Gltf m = new Gltf();
        for (Object me : need(LookJson.arr(root, "meshes"), "meshes")) {
            Object prim = need(LookJson.arr(me, "primitives"), "primitives").get(0);
            Map<String, Object> at = LookJson.obj(prim, "attributes");
            if (at == null) throw new IllegalArgumentException("a mesh without attributes");
            Mesh g = new Mesh();
            String nm = LookJson.str(me, "name");
            g.name = nm == null ? "" : nm;
            g.pos = (float[]) read(accs, views, buffers, LookJson.num(at, "POSITION", -1));
            g.nrm = at.containsKey("NORMAL") ? (float[]) read(accs, views, buffers, LookJson.num(at, "NORMAL", -1)) : new float[g.pos.length];
            g.uv = at.containsKey("TEXCOORD_0") ? (float[]) read(accs, views, buffers, LookJson.num(at, "TEXCOORD_0", -1)) : new float[g.pos.length / 3 * 2];
            if (((Map<String, Object>) prim).containsKey("indices")) g.idx = (int[]) read(accs, views, buffers, LookJson.num(prim, "indices", -1));
            else { g.idx = new int[g.pos.length / 3]; for (int i = 0; i < g.idx.length; i++) g.idx[i] = i; }
            g.materialIndex = LookJson.num(prim, "material", -1);
            String mn = mats != null && g.materialIndex >= 0 && g.materialIndex < mats.size() ? LookJson.str(mats.get(g.materialIndex), "name") : null;
            g.material = mn == null ? "" : mn;
            m.meshes.add(g);
        }
        return m;
    }

    private static <T> T need(T v, String what) {
        if (v == null) throw new IllegalArgumentException("the glTF has no " + what);
        return v;
    }

    /** One accessor: float[] for floats (5126), int[] for uint32 (5125), uint16 (5123), int16 (5122), bytes. */
    static Object read(List<Object> accs, List<Object> views, List<byte[]> buffers, int ai) {
        if (ai < 0 || ai >= accs.size()) throw new IllegalArgumentException("accessor " + ai + " is not there");
        Object a = accs.get(ai);
        Object v = views.get(LookJson.num(a, "bufferView", 0));
        byte[] buf = buffers.get(LookJson.num(v, "buffer", 0));
        int count = LookJson.num(a, "count", 0);
        String type = LookJson.str(a, "type");
        int n = "VEC3".equals(type) ? 3 : "VEC2".equals(type) ? 2 : "VEC4".equals(type) ? 4 : 1;
        int ct = LookJson.num(a, "componentType", 0);
        int csize = ct == 5126 || ct == 5125 ? 4 : ct == 5123 || ct == 5122 ? 2 : 1;
        int stride = LookJson.num(v, "byteStride", n * csize);
        int start = LookJson.num(v, "byteOffset", 0) + LookJson.num(a, "byteOffset", 0);
        if (count < 0 || start < 0 || (count > 0 && (long) start + (long) (count - 1) * stride + (long) n * csize > buf.length))
            throw new IllegalArgumentException("accessor " + ai + " reaches past its buffer");
        if (ct == 5126) {
            float[] f = new float[count * n];
            for (int i = 0; i < count; i++) for (int k = 0; k < n; k++) f[i * n + k] = Float.intBitsToFloat(le32(buf, start + i * stride + k * 4));
            return f;
        }
        int[] r = new int[count * n];
        for (int i = 0; i < count; i++)
            for (int k = 0; k < n; k++) {
                int o = start + i * stride + k * csize;
                r[i * n + k] = ct == 5125 ? le32(buf, o)
                        : ct == 5123 ? (buf[o] & 255) | (buf[o + 1] & 255) << 8
                        : ct == 5122 ? (short) ((buf[o] & 255) | (buf[o + 1] & 255) << 8)
                        : buf[o] & 255;
            }
        return r;
    }

    private static int le32(byte[] b, int o) { return (b[o] & 255) | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24; }
}
