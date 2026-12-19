package com.gmodmodels.client.gui;

import com.gmodmodels.api.SourceModelDescriptor;
import com.gmodmodels.common.emote.WosDynaBaseParser;
import com.gmodmodels.config.CustomFoldersStore.EntryKind;
import com.gmodmodels.source.mdl.MdlParser;
import com.gmodmodels.source.vfs.SourceVfs;
import com.gmodmodels.source.vmt.VmtParser;
import com.gmodmodels.source.vvd.VvdParser;
import com.gmodmodels.source.vtx.VtxParser;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Presentation-only filtering. Models in different mounts can resolve the same material names differently. */
final class ModelVariantFilter {
    private static final Pattern REGISTRATION = Pattern.compile(
            "(?i)\\bplayer_manager\\s*\\.\\s*AddValid(Model|Hands)\\s*\\(\\s*(?:\"[^\"]*\"|'[^']*'|\\w+)"
                    + "\\s*,\\s*[\"']([^\"'\\r\\n]+\\.mdl)[\"']");
    private static final Pattern AUXILIARY = Pattern.compile(
            "(?:^|[/_. -])(?:npcs?|friend(?:ly)?|ally|allies|enem(?:y|ies)|hostile|rebel|combine|ragdolls?|amigo|enemigo)(?=[/_. -]|$)");
    private static final Pattern PLAYER = Pattern.compile("(?:^|[/_. -])(?:pm|player|players|playermodel)(?=[/_. -]|$)");
    private static final Pattern HANDS = Pattern.compile(
            "/(?:arms?|hands?)(?:/|\\.mdl$)|(?:^|[/_. -])[cv]_?(?:arms|hands)(?=[/_. -]|$)");
    private static final Pattern PART = Pattern.compile(
            "(.+?)[_. -](?:arms?|hands?|head|legs?|feet|torso|body|upperbody|lowerbody)$");
    private static final Pattern ROLE_DIR = Pattern.compile(
            "(?:^|/)(?:npcs?|players?|playermodels?|pm|ragdolls?|friendly|hostile|enemy|friend|ally)(?=/)");

    // The VFS replaces this immutable snapshot on rescan and when mounting a new addon.
    private static WeakReference<List<SourceModelDescriptor>> snapshot = new WeakReference<>(null);
    private static Set<String> cachedModels = Set.of();
    private static Set<String> cachedHidden = Set.of();

    private ModelVariantFilter() {}

    static synchronized Set<String> hiddenModels(SourceVfs vfs, List<ModelTreeBuilder.CatalogItem> items) {
        Set<String> ids = new HashSet<>();
        for (var item : items) {
            if (item.kind() == EntryKind.MODEL && item.modelDescriptor() != null && !item.modelDescriptor().builtin()) {
                ids.add(item.id());
            }
        }
        var current = vfs.listModels();
        if (snapshot.get() == current && ids.equals(cachedModels)) {
            return cachedHidden;
        }
        Map<SourceVfs.Mount, List<SourceVfs.ModelEntry>> packs = new IdentityHashMap<>();
        for (String id : ids) {
            var entry = vfs.findModel(id);
            if (entry != null) {
                packs.computeIfAbsent(entry.primaryMount(), ignored -> new ArrayList<>()).add(entry);
            }
        }
        Set<String> hidden = new HashSet<>();
        packs.forEach((mount, entries) -> {
            if (entries.size() > 1) {
                inspectPack(vfs, mount, entries, hidden);
            }
        });
        snapshot = new WeakReference<>(current);
        cachedModels = ids;
        cachedHidden = Set.copyOf(hidden);
        return cachedHidden;
    }

    private enum Role { REGISTERED_PLAYER, PLAYER, REGULAR, AUXILIARY }
    private record Candidate(String id, String path, Role role) {}

    private static void inspectPack(SourceVfs vfs, SourceVfs.Mount mount, List<SourceVfs.ModelEntry> entries,
                                    Set<String> hidden) {
        Set<String> players = new HashSet<>();
        Set<String> hands = new HashSet<>();
        for (String script : mount.listPathsWithSuffix(".lua")) {
            if (!script.startsWith("lua/autorun/")) {
                continue;
            }
            byte[] lua = vfs.readBytesFromMountOnly(mount, script);
            if (lua == null) {
                continue;
            }
            String code = WosDynaBaseParser.stripCommentsPreservingStrings(new String(lua, StandardCharsets.UTF_8));
            var matcher = REGISTRATION.matcher(code);
            while (matcher.find()) {
                Set<String> target = matcher.group(1).equalsIgnoreCase("model") ? players : hands;
                target.add(SourceVfs.normalize(matcher.group(2)));
            }
        }

        Set<String> paths = new HashSet<>();
        for (var entry : entries) {
            paths.add(entry.mdlVirtualPath());
        }
        Map<String, List<Candidate>> families = new HashMap<>();
        Set<String> parts = new HashSet<>();
        for (var entry : entries) {
            String path = entry.mdlVirtualPath();
            String id = entry.descriptor().modelId();
            boolean registered = players.contains(path);
            if (!registered && (hands.contains(path) || isPart(path, paths))) {
                parts.add(id);
                continue;
            }
            String folder = path.substring(0, path.lastIndexOf('/') + 1);
            String stem = path.substring(folder.length(), path.length() - 4);
            String base = PLAYER.matcher(AUXILIARY.matcher(stem).replaceAll("")).replaceAll("");
            String family = ROLE_DIR.matcher(folder).replaceAll("") + base.replaceAll("^[_. -]+|[_. -]+$", "");
            Role role = registered ? Role.REGISTERED_PLAYER : AUXILIARY.matcher(path).find() ? Role.AUXILIARY
                    : PLAYER.matcher(path).find() ? Role.PLAYER : Role.REGULAR;
            families.computeIfAbsent(family, ignored -> new ArrayList<>()).add(new Candidate(id, path, role));
        }
        if (!families.isEmpty()) {
            hidden.addAll(parts);
        }
        for (var group : families.values()) {
            if (group.size() < 2 || group.stream().noneMatch(c -> c.role == Role.AUXILIARY || c.path.endsWith("_pm.mdl"))) {
                continue;
            }
            group.sort(Comparator.comparing(Candidate::role).thenComparing(Candidate::path));
            Map<Appearance, List<Candidate>> visible = new HashMap<>();
            for (Candidate candidate : group) {
                try {
                    Appearance key = appearance(vfs, mount, candidate.path);
                    List<Candidate> peers = visible.computeIfAbsent(key, ignored -> new ArrayList<>());
                    boolean duplicate = false;
                    for (Candidate peer : peers) {
                        boolean pmCopy = peer.path.endsWith("_pm.mdl")
                                && peer.path.equals(candidate.path.substring(0, candidate.path.length() - 4) + "_pm.mdl");
                        if ((candidate.role == Role.AUXILIARY || (candidate.role != Role.REGISTERED_PLAYER && pmCopy))
                                && sameGeometry(mount, peer.path, candidate.path)) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (duplicate) {
                        hidden.add(candidate.id);
                    } else {
                        peers.add(candidate);
                    }
                } catch (IOException | RuntimeException ignored) {
                    // An incomplete or unsupported asset cannot prove a duplicate. Leave it selectable.
                }
            }
        }
    }

    private static boolean isPart(String path, Set<String> paths) {
        if (HANDS.matcher(path).find()) {
            return true;
        }
        String stem = path.substring(0, path.length() - 4);
        var part = PART.matcher(stem);
        if (part.matches()) {
            return hasSibling(paths, part.group(1));
        }
        for (String suffix : List.of("carms", "arms", "hands", "_vm")) {
            if (stem.endsWith(suffix) && hasSibling(paths, stem.substring(0, stem.length() - suffix.length()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSibling(Set<String> paths, String stem) {
        return paths.contains(stem + ".mdl") || paths.contains(stem + "_pm.mdl");
    }

    private record Appearance(List<String> names, List<String> dirs, List<String> materials,
                              String skins, List<MdlParser.MdlBodyPart> bodyParts) {}

    private static Appearance appearance(SourceVfs vfs, SourceVfs.Mount mount, String path) throws IOException {
        var mdl = MdlParser.parseAppearance(mount.read(path));
        // Match SourceModelManager's search order. A shared explicit directory takes priority over local files.
        var dirs = new ArrayList<>(mdl.textureDirs());
        dirs.add(path.substring(0, path.lastIndexOf('/') + 1));
        dirs.add("");
        List<String> materials = new ArrayList<>();
        for (String name : mdl.textureNames()) {
            materials.add(resolveMaterial(vfs, mount, dirs, name));
        }
        // Bodygroup labels can vary between compiles. Preserve every option and its order and mesh assignments.
        var groups = mdl.bodyParts().stream()
                .map(part -> new MdlParser.MdlBodyPart("", part.base(), part.models())).toList();
        return new Appearance(mdl.textureNames(), mdl.textureDirs(), materials, Arrays.deepToString(mdl.skinFamilies()), groups);
    }

    private static String resolveMaterial(SourceVfs vfs, SourceVfs.Mount mount, List<String> dirs, String name) {
        for (String extension : List.of(".vmt", ".vtf")) {
            for (String dir : dirs) {
                String path = VmtParser.normalizeMaterialPath(dir.isEmpty() ? name : dir + "/" + name, extension);
                if (vfs.exists(path, mount)) {
                    return path;
                }
            }
        }
        return name;
    }

    private static boolean sameGeometry(SourceVfs.Mount mount, String first, String second) throws IOException {
        String a = first.substring(0, first.length() - 4);
        String b = second.substring(0, second.length() - 4);
        if (!sameVertices(mount.read(a + ".vvd"), mount.read(b + ".vvd"))) {
            return false;
        }
        for (String ext : List.of(".dx90.vtx", ".dx80.vtx", ".vtx")) {
            if (mount.exists(a + ext) || mount.exists(b + ext)) {
                byte[] x = mount.read(a + ext);
                byte[] y = mount.read(b + ext);
                // Offset 16 holds the parent MDL checksum, which also changes for animation-only differences.
                return x != null && y != null && x.length >= 36 && x.length == y.length
                        && littleEndian(x).getInt(0) == VtxParser.VTX_VERSION
                        && Arrays.equals(x, 0, 16, y, 0, 16) && Arrays.equals(x, 20, x.length, y, 20, y.length);
            }
        }
        return false;
    }

    private static boolean sameVertices(byte[] x, byte[] y) {
        if (x == null || y == null || x.length < 64 || x.length != y.length) {
            return false;
        }
        ByteBuffer a = littleEndian(x);
        ByteBuffer b = littleEndian(y);
        int start = a.getInt(56);
        int count = a.getInt(16);
        if (a.getInt(0) != VvdParser.VVD_MAGIC || a.getInt(4) != VvdParser.VVD_VERSION
                || start < 64 || count <= 0 || count > (x.length - start) / VvdParser.VERTEX_STRIDE_BYTES
                || !Arrays.equals(x, 0, 8, y, 0, 8) || !Arrays.equals(x, 12, start, y, 12, start)) {
            return false;
        }
        if (Arrays.equals(x, start, x.length, y, start, y.length)) {
            return true;
        }
        // Recompiling identical meshes can round the normals differently. Keep positions, UVs and weights exact.
        int end = start + count * VvdParser.VERTEX_STRIDE_BYTES;
        for (int i = start; i < end; i += VvdParser.VERTEX_STRIDE_BYTES) {
            if (!Arrays.equals(x, i, i + 28, y, i, i + 28) || !Arrays.equals(x, i + 40, i + 48, y, i + 40, i + 48)) {
                return false;
            }
            for (int j = i + 28; j < i + 40; j += 4) {
                if (!(Math.abs(a.getFloat(j) - b.getFloat(j)) <= 1e-6f)) {
                    return false;
                }
            }
        }
        if (Arrays.equals(x, end, x.length, y, end, y.length)) {
            return true;
        }
        // Tangents are derived from the same normals and may inherit their rounding error.
        if (a.getInt(60) != end || x.length - end != count * VvdParser.TANGENT_STRIDE_BYTES) {
            return false;
        }
        for (int j = end; j < x.length; j += 4) {
            if (!(Math.abs(a.getFloat(j) - b.getFloat(j)) <= 2e-6f)) {
                return false;
            }
        }
        return true;
    }

    private static ByteBuffer littleEndian(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
