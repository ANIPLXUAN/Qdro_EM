package com.max2idea.android.limbo.ui.glass;

/**
 * 多矩形液态玻璃 GLSL（OpenGL ES 2.0）。
 *
 * 玻璃数学完全复用 {@link GlassShader#LIB}：SDF → 倒角折射 → 7 点色散 → 白边 → 内阴影。
 * 两边共用同一份代码，参数改一处全 app 生效，不会出现"卡片和底栏不是同一种玻璃"。
 *
 * 区别只有两点：
 *   - 一次能画 MAX 个圆角矩形（卡片、按钮、工具条、列表项各算一块），
 *     一块 TextureView、一次 draw、一张纹理 —— 一屏十几块也不会各开一个 GL 上下文；
 *   - 这一层是全屏覆盖的，外面有余量，所以能画 iOS 那圈外阴影（单块面板画不了）。
 */
final class GlassCardsShader {

    /** 一屏最多同时画的玻璃块。超出的按可见区域优先。 */
    static final int MAX = 12;

    private GlassCardsShader() {
    }

    static final String VERTEX = GlassShader.VERTEX;

    static final String FRAGMENT = build();

    private static String build() {
        StringBuilder sb = new StringBuilder();

        sb.append("precision highp float;\n");
        sb.append("varying vec2 vLocal;\n");
        sb.append("uniform vec4  uRects[").append(MAX).append("];\n");   // x,y,w,h（px）
        sb.append("uniform float uRadii[").append(MAX).append("];\n");
        sb.append("uniform float uMasks[").append(MAX).append("];\n");
        sb.append("uniform float uBand;\n");
        sb.append("uniform float uRefract;\n");
        sb.append("uniform float uDepth;\n");
        sb.append("uniform float uDisp;\n");
        sb.append("uniform float uBlur;\n");
        sb.append("uniform float uRimWidth;\n");
        sb.append("uniform float uRim;\n");
        sb.append("uniform float uFalloff;\n");
        sb.append("uniform vec3  uTint;\n");
        sb.append("uniform float uTintAmount;\n");
        sb.append("uniform vec2  uLight;\n");
        sb.append("uniform float uSat;\n");
        sb.append("uniform float uInner;\n");
        sb.append("uniform float uInnerAmount;\n");
        sb.append("uniform float uZoom;\n");
        sb.append("uniform float uShadow;\n");
        sb.append("uniform float uShadowAmount;\n");
        sb.append("uniform vec4  uBBox;\n");                            // 所有玻璃块的并集（含阴影余量）

        // 公共玻璃数学（sdRoundRect / sdfNormal / sampleSoft / glassSurface）
        sb.append(GlassShader.LIB);
        sb.append("\n");

        sb.append("void main() {\n");
        sb.append("    vec2 p = vLocal * uSize;\n");
        // 包围盒外直接丢弃：整屏只有玻璃那块在算 SDF，其余像素零开销
        sb.append("    if (p.x < uBBox.x || p.y < uBBox.y || p.x > uBBox.z || p.y > uBBox.w) discard;\n");

        sb.append("    float sdSel = 1.0e9;\n");
        sb.append("    float hit = 0.0;\n");
        sb.append("    vec2 qSel = vec2(0.0);\n");
        sb.append("    vec2 halfSel = vec2(0.0);\n");
        sb.append("    vec2 orgSel = vec2(0.0);\n");
        sb.append("    float radSel = 0.0;\n");

        // 逐块求 SDF，取"最近"的那块；常量下标，符合 GLES2 规则
        for (int i = 0; i < MAX; i++) {
            sb.append("    if (uMasks[").append(i).append("] > 0.5) {\n");
            sb.append("        vec2 half").append(i).append(" = uRects[").append(i).append("].zw * 0.5;\n");
            sb.append("        vec2 q").append(i).append(" = p - uRects[").append(i).append("].xy - half").append(i).append(";\n");
            sb.append("        float sd").append(i).append(" = sdRoundRect(q").append(i).append(", half").append(i)
                    .append(", uRadii[").append(i).append("]);\n");
            sb.append("        if (sd").append(i).append(" < sdSel) {\n");
            sb.append("            sdSel = sd").append(i).append(";\n");
            sb.append("            qSel = q").append(i).append(";\n");
            sb.append("            halfSel = half").append(i).append(";\n");
            sb.append("            orgSel = uRects[").append(i).append("].xy;\n");
            sb.append("            radSel = uRadii[").append(i).append("];\n");
            sb.append("            hit = 1.0;\n");
            sb.append("        }\n");
            sb.append("    }\n");
        }

        sb.append("\n");
        sb.append("    if (hit < 0.5) discard;\n");
        sb.append("\n");
        // 玻璃外面：外阴影。半径 = uShadow，4 次方衰减，贴近 iOS 那种"很淡但撑得起厚度"
        sb.append("    if (sdSel > 0.0) {\n");
        sb.append("        if (uShadowAmount < 0.001) discard;\n");
        sb.append("        float f = clamp(1.0 - sdSel / max(uShadow, 1.0), 0.0, 1.0);\n");
        sb.append("        float a2 = f * f * f * uShadowAmount;\n");
        sb.append("        if (a2 <= 0.002) discard;\n");
        sb.append("        gl_FragColor = vec4(0.0, 0.0, 0.0, a2);\n");
        sb.append("        return;\n");
        sb.append("    }\n");

        sb.append("\n");
        sb.append("    float a = clamp(0.5 - sdSel, 0.0, 1.0);\n");
        sb.append("    if (a <= 0.0) discard;\n");

        // 整层和截图 1:1，uv 就是像素坐标除尺寸
        sb.append("    vec2 sp = halfSel + qSel * (1.0 - uZoom);\n");
        sb.append("    vec2 uvBase = (orgSel + sp) / max(uSize, vec2(1.0));\n");
        sb.append("    vec2 texel = 1.0 / max(uSize, vec2(1.0));\n");

        sb.append("\n");
        sb.append("    vec3 col = glassSurface(qSel, halfSel, radSel, uvBase, texel,\n");
        sb.append("                            vec4(uBlur, uRefract, uBand, uDepth),\n");
        sb.append("                            vec4(uDisp, uRimWidth, uRim, uFalloff),\n");
        sb.append("                            vec4(uTintAmount, uSat, uInner, uInnerAmount),\n");
        sb.append("                            uTint, uLight);\n");
        sb.append("    gl_FragColor = vec4(col * a, a);\n");
        sb.append("}\n");

        return sb.toString();
    }
}
