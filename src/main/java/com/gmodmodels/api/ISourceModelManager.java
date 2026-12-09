package com.gmodmodels.api;

import com.gmodmodels.source.model.LoadedSourceModel;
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
}
