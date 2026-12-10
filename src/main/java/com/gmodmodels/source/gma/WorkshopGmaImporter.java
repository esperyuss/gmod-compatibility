package com.gmodmodels.source.gma;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Non-destructive scanner and importer for Garry's Mod Steam Workshop {@code .gma} and legacy
 * compressed {@code .bin} addon files (e.g. {@code steamapps/workshop/content/4000/<workshopId>/*.gma}
 * or {@code *_legacy.bin}).
 *
 * <p>Strictly copies discovered {@code .gma} files (or decompresses inner {@code GMAD} payloads from
 * {@code .bin} archives) into {@code gmod_models/} renamed after their Workshop subfolder and NEVER
 * moves, deletes, or modifies any file inside the Steam Workshop folder.
 *
 * <p>100% server-safe (zero client or LWJGL dependencies).
 */
public final class WorkshopGmaImporter {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorkshopGmaImporter.class);

    public record DiscoveredWorkshopGma(
            Path sourceFile,
            String subfolderName,
            String targetFileName,
            long sizeBytes,
            boolean alreadyUpToDate
    ) {
    }

    public record ImportResult(
            int copiedCount,
            int skippedCount,
            int failedCount,
            List<String> importedFileNames,
            @Nullable String errorMessage
    ) {
        public ImportResult {
            importedFileNames = importedFileNames != null ? List.copyOf(importedFileNames) : List.of();
        }
    }

    private WorkshopGmaImporter() {
    }

    public static Optional<Path> parseUserPath(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String cleaned = raw.trim();
        if (cleaned.length() >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Path.of(cleaned));
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }

    public static List<DiscoveredWorkshopGma> scanWorkshop(
            @Nullable Path workshopRoot,
            @Nullable Path targetModelsDir
    ) {
        if (workshopRoot == null || !Files.exists(workshopRoot)) {
            return List.of();
        }

        // Case 1: Direct .gma or .bin file path (e.g. ...\4000\3787118085\3787118085_via_crowbar.gma,
        // ...\4000\555148163\396679215174474006_legacy.bin, or a file already inside gmod_models/)
        if (Files.isRegularFile(workshopRoot)) {
            Path fileNamePath = workshopRoot.getFileName();
            if (fileNamePath == null || !WorkshopBinExtractor.isGmaOrBinFileName(workshopRoot)) {
                return List.of();
            }
            boolean isBin = WorkshopBinExtractor.isBinFileName(workshopRoot);
            long expectedSizeBytes;
            long displaySizeBytes;
            @Nullable String addonName;
            if (isBin) {
                WorkshopBinExtractor.ProbeResult probe = WorkshopBinExtractor.probeGmaBin(workshopRoot);
                if (probe == null) {
                    return List.of();
                }
                expectedSizeBytes = probe.uncompressedSizeBytes();
                displaySizeBytes = expectedSizeBytes > 0L ? expectedSizeBytes : safeFileSize(workshopRoot);
                addonName = probe.addonName();
            } else {
                displaySizeBytes = safeFileSize(workshopRoot);
                if (displaySizeBytes < 0L) {
                    return List.of();
                }
                expectedSizeBytes = displaySizeBytes;
                addonName = GmaArchive.readAddonName(workshopRoot);
            }
            String fileName = fileNamePath.toString();
            String stem = stripExtension(fileName);
            Path parent = workshopRoot.getParent();
            String subfolderName = (parent != null && parent.getFileName() != null)
                    ? parent.getFileName().toString()
                    : stem;
            boolean alreadyInPlace = isInsideDirectory(workshopRoot, targetModelsDir);
            String targetFileName;
            boolean alreadyUpToDate;
            if (alreadyInPlace && !isBin) {
                targetFileName = fileName;
                alreadyUpToDate = true;
            } else {
                String baseName = resolvePreferredBaseName(addonName, stem);
                Set<String> used = new HashSet<>();
                targetFileName = allocateUniqueTargetName(baseName, used);
                alreadyUpToDate = isAlreadyUpToDate(targetModelsDir, targetFileName, workshopRoot, expectedSizeBytes, isBin);
            }
            return List.of(new DiscoveredWorkshopGma(
                    workshopRoot,
                    subfolderName,
                    targetFileName,
                    Math.max(0L, displaySizeBytes),
                    alreadyUpToDate
            ));
        }

        if (!Files.isDirectory(workshopRoot)) {
            return List.of();
        }
        boolean sourceInsideTargetDir = isSameDirectory(workshopRoot, targetModelsDir)
                || isInsideDirectory(workshopRoot, targetModelsDir);

        List<Path> directGmas = new ArrayList<>();
        List<Path> subDirs = new ArrayList<>();
        try (Stream<Path> children = Files.list(workshopRoot)) {
            List<Path> sorted = children
                    .sorted(Comparator.comparing(
                            p -> p.getFileName() != null ? p.getFileName().toString() : "",
                            String.CASE_INSENSITIVE_ORDER
                    ))
                    .toList();
            for (Path child : sorted) {
                if (Files.isDirectory(child)) {
                    subDirs.add(child);
                } else if (Files.isRegularFile(child)
                        && WorkshopBinExtractor.isGmaOrBinFileName(child)) {
                    directGmas.add(child);
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Failed listing Workshop folder {}: {}", workshopRoot, e.getMessage());
            return List.of();
        }

        Set<String> usedTargetNamesLower = new HashSet<>();
        List<DiscoveredWorkshopGma> discovered = new ArrayList<>();

        // Case 2: Single Workshop item folder containing .gma / .bin file(s) directly (e.g. ...\4000\3787118085
        // or gmod_models/ itself)
        if (!directGmas.isEmpty()) {
            Path rootName = workshopRoot.getFileName();
            String folderName = rootName != null ? rootName.toString() : "addon";
            String baseName = sanitizeFolderName(folderName);
            for (Path srcFile : directGmas) {
                boolean isBin = WorkshopBinExtractor.isBinFileName(srcFile);
                long expectedSizeBytes;
                long displaySizeBytes;
                @Nullable String addonName;
                if (isBin) {
                    WorkshopBinExtractor.ProbeResult probe = WorkshopBinExtractor.probeGmaBin(srcFile);
                    if (probe == null) {
                        continue;
                    }
                    expectedSizeBytes = probe.uncompressedSizeBytes();
                    displaySizeBytes = expectedSizeBytes > 0L ? expectedSizeBytes : safeFileSize(srcFile);
                    addonName = probe.addonName();
                } else {
                    displaySizeBytes = safeFileSize(srcFile);
                    if (displaySizeBytes < 0L) {
                        continue;
                    }
                    expectedSizeBytes = displaySizeBytes;
                    addonName = GmaArchive.readAddonName(srcFile);
                }
                String targetFileName;
                boolean alreadyUpToDate;
                boolean inTargetDir = sourceInsideTargetDir || isInsideDirectory(srcFile, targetModelsDir);
                if (inTargetDir && !isBin) {
                    targetFileName = srcFile.getFileName() != null
                            ? srcFile.getFileName().toString()
                            : allocateUniqueTargetName(baseName, usedTargetNamesLower);
                    usedTargetNamesLower.add(targetFileName.toLowerCase(Locale.ROOT));
                    alreadyUpToDate = true;
                } else if (inTargetDir) {
                    String fallbackStem = srcFile.getFileName() != null
                            ? stripExtension(srcFile.getFileName().toString())
                            : baseName;
                    String preferred = resolvePreferredBaseName(addonName, fallbackStem);
                    targetFileName = allocateUniqueTargetName(preferred, usedTargetNamesLower);
                    alreadyUpToDate = isAlreadyUpToDate(targetModelsDir, targetFileName, srcFile, expectedSizeBytes, true);
                } else {
                    String preferred = resolvePreferredBaseName(addonName, baseName);
                    targetFileName = allocateUniqueTargetName(preferred, usedTargetNamesLower);
                    alreadyUpToDate = isAlreadyUpToDate(targetModelsDir, targetFileName, srcFile, expectedSizeBytes, isBin);
                }
                discovered.add(new DiscoveredWorkshopGma(
                        srcFile,
                        folderName,
                        targetFileName,
                        Math.max(0L, displaySizeBytes),
                        alreadyUpToDate
                ));
            }
        }

        // Case 3: Parent Workshop root (e.g. ...\steamapps\workshop\content\4000) with <workshopId> subfolders
        for (Path subDir : subDirs) {
            if (!sourceInsideTargetDir && isSameDirectory(subDir, targetModelsDir)) {
                continue;
            }
            Path subFileName = subDir.getFileName();
            String subfolderName = subFileName != null ? subFileName.toString() : "addon";
            String baseName = sanitizeFolderName(subfolderName);

            List<Path> gmaFiles;
            try (Stream<Path> walk = Files.walk(subDir)) {
                gmaFiles = walk
                        .filter(Files::isRegularFile)
                        .filter(WorkshopBinExtractor::isGmaOrBinFileName)
                        .sorted(Comparator.comparing(
                                p -> subDir.relativize(p).toString(),
                                String.CASE_INSENSITIVE_ORDER
                        ))
                        .toList();
            } catch (IOException e) {
                LOGGER.warn("Failed scanning Workshop subfolder {}: {}", subDir, e.getMessage());
                continue;
            }

            for (Path srcFile : gmaFiles) {
                boolean isBin = WorkshopBinExtractor.isBinFileName(srcFile);
                long expectedSizeBytes;
                long displaySizeBytes;
                @Nullable String addonName;
                if (isBin) {
                    WorkshopBinExtractor.ProbeResult probe = WorkshopBinExtractor.probeGmaBin(srcFile);
                    if (probe == null) {
                        continue;
                    }
                    expectedSizeBytes = probe.uncompressedSizeBytes();
                    displaySizeBytes = expectedSizeBytes > 0L ? expectedSizeBytes : safeFileSize(srcFile);
                    addonName = probe.addonName();
                } else {
                    displaySizeBytes = safeFileSize(srcFile);
                    if (displaySizeBytes < 0L) {
                        continue;
                    }
                    expectedSizeBytes = displaySizeBytes;
                    addonName = GmaArchive.readAddonName(srcFile);
                }

                String targetFileName;
                boolean alreadyUpToDate;
                boolean inTargetDir = sourceInsideTargetDir || isInsideDirectory(srcFile, targetModelsDir);
                if (inTargetDir && !isBin) {
                    targetFileName = srcFile.getFileName() != null
                            ? srcFile.getFileName().toString()
                            : allocateUniqueTargetName(baseName, usedTargetNamesLower);
                    usedTargetNamesLower.add(targetFileName.toLowerCase(Locale.ROOT));
                    alreadyUpToDate = true;
                } else if (inTargetDir) {
                    String fallbackStem = srcFile.getFileName() != null
                            ? stripExtension(srcFile.getFileName().toString())
                            : baseName;
                    String preferred = resolvePreferredBaseName(addonName, fallbackStem);
                    targetFileName = allocateUniqueTargetName(preferred, usedTargetNamesLower);
                    alreadyUpToDate = isAlreadyUpToDate(targetModelsDir, targetFileName, srcFile, expectedSizeBytes, true);
                } else {
                    String preferred = resolvePreferredBaseName(addonName, baseName);
                    targetFileName = allocateUniqueTargetName(preferred, usedTargetNamesLower);
                    alreadyUpToDate = isAlreadyUpToDate(targetModelsDir, targetFileName, srcFile, expectedSizeBytes, isBin);
                }

                discovered.add(new DiscoveredWorkshopGma(
                        srcFile,
                        subfolderName,
                        targetFileName,
                        Math.max(0L, displaySizeBytes),
                        alreadyUpToDate
                ));
            }
        }

        return List.copyOf(discovered);
    }

    public static ImportResult importFromWorkshop(
            @Nullable Path workshopRoot,
            @Nullable Path targetModelsDir
    ) {
        if (workshopRoot == null || !Files.exists(workshopRoot) || targetModelsDir == null) {
            return new ImportResult(0, 0, 0, List.of(), "Workshop folder or GMA file does not exist");
        }
        if (Files.isRegularFile(workshopRoot)) {
            if (!WorkshopBinExtractor.isGmaOrBinFileName(workshopRoot)) {
                return new ImportResult(0, 0, 0, List.of(), "Selected file is not a .gma or .bin archive");
            }
            if (WorkshopBinExtractor.isBinFileName(workshopRoot)
                    && WorkshopBinExtractor.probeGmaBin(workshopRoot) == null) {
                return new ImportResult(0, 0, 0, List.of(), "Selected .bin file does not contain a valid GMAD archive");
            }
        } else if (!Files.isDirectory(workshopRoot)) {
            return new ImportResult(0, 0, 0, List.of(), "Workshop folder does not exist");
        }

        List<DiscoveredWorkshopGma> items = scanWorkshop(workshopRoot, targetModelsDir);
        return importSelected(items, targetModelsDir);
    }

    /**
     * Convenience entry point for importing a single {@code .gma} file or single Workshop addon folder
     * non-destructively into {@code targetModelsDir}.
     */
    public static ImportResult importSingleGma(
            @Nullable Path gmaFileOrAddonDir,
            @Nullable Path targetModelsDir
    ) {
        return importFromWorkshop(gmaFileOrAddonDir, targetModelsDir);
    }

    /**
     * Copies a caller-selected subset of discovered Workshop {@code .gma} entries non-destructively
     * into {@code targetModelsDir}.
     */
    public static ImportResult importSelected(
            @Nullable List<DiscoveredWorkshopGma> items,
            @Nullable Path targetModelsDir
    ) {
        if (targetModelsDir == null) {
            return new ImportResult(0, 0, 0, List.of(), "Target gmod_models directory is null");
        }
        try {
            Files.createDirectories(targetModelsDir);
        } catch (IOException e) {
            LOGGER.warn("Failed creating target gmod_models directory {}: {}", targetModelsDir, e.getMessage());
            return new ImportResult(0, 0, 0, List.of(), "Failed to create gmod_models directory: " + e.getMessage());
        }
        if (items == null || items.isEmpty()) {
            return new ImportResult(0, 0, 0, List.of(), null);
        }

        int copied = 0;
        int skipped = 0;
        int failed = 0;
        List<String> importedNames = new ArrayList<>();

        for (DiscoveredWorkshopGma item : items) {
            if (item == null || item.sourceFile() == null) {
                continue;
            }
            boolean isBin = WorkshopBinExtractor.isBinFileName(item.sourceFile());
            if (item.alreadyUpToDate() || (!isBin && isInsideDirectory(item.sourceFile(), targetModelsDir))) {
                skipped++;
                continue;
            }
            Path dest = targetModelsDir.resolve(item.targetFileName());
            if (isSameDirectory(item.sourceFile(), dest)) {
                skipped++;
                continue;
            }
            try {
                // Non-destructive copy/extract ONLY — never move, delete, or modify Workshop originals
                if (isBin) {
                    WorkshopBinExtractor.extractGmaFromBin(item.sourceFile(), dest);
                } else {
                    Files.copy(item.sourceFile(), dest, StandardCopyOption.REPLACE_EXISTING);
                }
                copied++;
                importedNames.add(item.targetFileName());
            } catch (IOException e) {
                failed++;
                LOGGER.warn("Failed importing Workshop {} '{}' to '{}': {}",
                        isBin ? "BIN" : "GMA", item.sourceFile(), dest, e.getMessage());
            }
        }

        return new ImportResult(copied, skipped, failed, importedNames, null);
    }

    private static long safeFileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            LOGGER.warn("Failed reading size of Workshop archive {}: {}", path, e.getMessage());
            return -1L;
        }
    }

    private static boolean isAlreadyUpToDate(
            @Nullable Path targetModelsDir,
            String targetFileName,
            Path sourceFile,
            long expectedUncompressedSizeBytes,
            boolean isBin
    ) {
        if (targetModelsDir == null) {
            return false;
        }
        Path dest = targetModelsDir.resolve(targetFileName);
        try {
            if (!Files.isRegularFile(dest)) {
                return false;
            }
            long destSize = Files.size(dest);
            if (expectedUncompressedSizeBytes > 0L) {
                return destSize == expectedUncompressedSizeBytes;
            }
            if (isBin) {
                return destSize >= 4L
                        && Files.getLastModifiedTime(dest).toMillis() >= Files.getLastModifiedTime(sourceFile).toMillis();
            }
            return false;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String resolvePreferredBaseName(@Nullable String addonName, String fallback) {
        String cleanAddon = GmaArchive.sanitizeAddonFileName(addonName);
        if (cleanAddon != null && !cleanAddon.isBlank()) {
            return cleanAddon;
        }
        return sanitizeFolderName(fallback);
    }

    private static String sanitizeFolderName(String raw) {
        if (raw == null) {
            return "addon";
        }
        String sanitized = raw.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return sanitized.isEmpty() ? "addon" : sanitized;
    }

    private static String allocateUniqueTargetName(String baseName, Set<String> usedLower) {
        String first = baseName + ".gma";
        if (usedLower.add(first.toLowerCase(Locale.ROOT))) {
            return first;
        }
        int suffix = 2;
        while (true) {
            String candidate = baseName + "_" + suffix++ + ".gma";
            if (usedLower.add(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
    }

    private static boolean isSameDirectory(@Nullable Path a, @Nullable Path b) {
        if (a == null || b == null || !Files.exists(a) || !Files.exists(b)) {
            return false;
        }
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    private static boolean isInsideDirectory(@Nullable Path path, @Nullable Path dir) {
        if (path == null || dir == null || !Files.exists(path) || !Files.exists(dir)) {
            return false;
        }
        try {
            Path realPath = path.toRealPath();
            Path realDir = dir.toRealPath();
            return realPath.startsWith(realDir);
        } catch (IOException e) {
            Path normPath = path.toAbsolutePath().normalize();
            Path normDir = dir.toAbsolutePath().normalize();
            return normPath.startsWith(normDir);
        }
    }
}
