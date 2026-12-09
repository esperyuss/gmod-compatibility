package com.gmodmodels.api;

import com.gmodmodels.source.model.LoadedSourceModel;

/**
 * Service interface for evaluating skeletal animations, IK, jiggle bones, and facial flexes.
 */
public interface IAnimationService {
    /**
     * Evaluates a model's skeletal pose and resolved flex weights for a given entity instance.
     *
     * @param instanceKey Stable key identifying the entity/preview instance for stateful jiggle/blink simulation.
     * @param model       Loaded Source model to evaluate.
     * @param input       Per-frame entity state and appearance configuration.
     * @return Evaluated pose matrices and resolved flex weights.
     */
    ModelPoseResult evaluate(String instanceKey, LoadedSourceModel model, EntityAnimInput input);

    /**
     * Evicts stateful simulation data associated with {@code instanceKey}.
     */
    void evictInstance(String instanceKey);

    /**
     * Clears all stateful per-instance animation buffers.
     */
    void clearAll();
}
