package com.gmodmodels.client.render;

import java.lang.reflect.Method;

/**
 * Reflection-based compatibility detector for Iris Shaders ({@code net.irisshaders.iris.api.v0.IrisApi}).
 */
public final class IrisCompat {
    private static final boolean IRIS_PRESENT;
    private static final Method GET_INSTANCE_METHOD;
    private static final Method IS_SHADER_PACK_IN_USE_METHOD;
    private static final Method IS_RENDERING_SHADOW_PASS_METHOD;

    static {
        boolean present = false;
        Method getInstance = null;
        Method isInUse = null;
        Method isShadowPass = null;
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            getInstance = apiClass.getMethod("getInstance");
            isInUse = apiClass.getMethod("isShaderPackInUse");
            try {
                isShadowPass = apiClass.getMethod("isRenderingShadowPass");
            } catch (Throwable ignored) {
                isShadowPass = null;
            }
            present = true;
        } catch (Throwable ignored) {
            present = false;
        }
        IRIS_PRESENT = present;
        GET_INSTANCE_METHOD = getInstance;
        IS_SHADER_PACK_IN_USE_METHOD = isInUse;
        IS_RENDERING_SHADOW_PASS_METHOD = isShadowPass;
    }

    private IrisCompat() {
    }

    /**
     * Returns {@code true} if Iris is installed and a shaderpack is currently active.
     */
    public static boolean isShaderPackInUse() {
        if (!IRIS_PRESENT || GET_INSTANCE_METHOD == null || IS_SHADER_PACK_IN_USE_METHOD == null) {
            return false;
        }
        try {
            Object api = GET_INSTANCE_METHOD.invoke(null);
            if (api == null) {
                return false;
            }
            Object result = IS_SHADER_PACK_IN_USE_METHOD.invoke(api);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns {@code true} if Iris is currently rendering a shader shadow pass.
     */
    public static boolean isRenderingShadowPass() {
        if (!IRIS_PRESENT || GET_INSTANCE_METHOD == null || IS_RENDERING_SHADOW_PASS_METHOD == null) {
            return false;
        }
        try {
            Object api = GET_INSTANCE_METHOD.invoke(null);
            if (api == null) {
                return false;
            }
            Object result = IS_RENDERING_SHADOW_PASS_METHOD.invoke(api);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
