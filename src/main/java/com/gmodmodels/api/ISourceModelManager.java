package com.gmodmodels.api;

import com.gmodmodels.common.weapon.WeaponAnimationMap;
import com.gmodmodels.common.weapon.WeaponLuaHints;
import com.gmodmodels.source.model.LoadedSourceModel;
import com.gmodmodels.source.vfs.SourceVfs;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;

/**
 * Service interface for discovering, loading, and caching Source Engine models.
 */
public interface ISourceModelManager {
    /**
     * Clears cached models and rescans built-in and external model directories.
     */
    void reloadAll();

    /**
     * Computes a lightweight fingerprint of {@link #getModelsDirectory()} and triggers {@link #reloadAll()}
     * only if entries have been added, removed, or modified since the last reload.
     *
     * @return {@code true} if the directory changed and models/emotes were reloaded, {@code false} otherwise.
     */
    default boolean reloadIfDirectoryChanged() {
        return false;
    }

    /**
     * Returns descriptors for all currently discovered Source models.
     */
    List<SourceModelDescriptor> listModels();

    /**
     * Retrieves a cached model or loads it by {@code modelId}.
     *
     * @return The loaded model, or {@code null} if the ID could not be resolved or failed to parse.
     */
    @Nullable LoadedSourceModel getOrLoad(String modelId);

    /**
     * Returns the root directory on disk where user-supplied Source models are stored.
     */
    Path getModelsDirectory();

    /**
     * Returns companion MDL metadata (surfaceprop, keyvalues, raw Source bounds, sequence activities &amp; events)
     * for {@code modelId}, loading the model if needed.
     */
    default @Nullable SourceModelMetadata getMetadata(String modelId) {
        return null;
    }

    /**
     * Returns parsed SWEP Lua metadata for {@code modelId} if a matching {@code lua/weapons/*.lua}
     * resides in the same VFS mount, or {@code null}.
     */
    default @Nullable WeaponLuaHints getWeaponLuaHints(String modelId) {
        return null;
    }

    /**
     * Returns parsed SWEP Lua metadata for a {@code (viewmodel, worldmodel)} pair, allowing variants
     * sharing the same viewmodel (e.g. TFA {@code VElements}/{@code ViewModelBoneMods} weapons) to
     * resolve their own distinct {@code WeaponLuaHints}.
     */
    default @Nullable WeaponLuaHints getWeaponLuaHints(String modelId, @Nullable String worldModelId) {
        return getWeaponLuaHints(modelId);
    }

    /**
     * Returns the semantic {@link WeaponAnimationMap} categorizing every sequence of {@code modelId},
     * or {@code null} if the model could not be loaded.
     */
    default @Nullable WeaponAnimationMap getWeaponAnimationMap(String modelId) {
        return null;
    }

    /**
     * Returns the backing {@link SourceVfs}, if available.
     */
    default @Nullable SourceVfs getVfs() {
        return null;
    }

    /**
     * Reads raw bytes of {@code virtualPath} (e.g. {@code sound/dh2_draw_1.wav}) preferring the VFS mount
     * that owns {@code modelId}.
     */
    default byte @Nullable [] readAssetBytes(String modelId, String virtualPath) {
        return null;
    }

    /**
     * Lists normalized virtual paths ending with {@code suffix} in the same VFS mount as {@code modelId}.
     */
    default List<String> listMountPaths(String modelId, String suffix) {
        return List.of();
    }
}
