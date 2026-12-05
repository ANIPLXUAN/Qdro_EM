package com.max2idea.android.limbo.ui.glass;

/**
 * 液态玻璃 GLSL 源码（OpenGL ES 2.0）。
 *
 * 这里的数学是照 kyant0/Backdrop 的 AGSL 逐行搬过来的，顺序不能换：
 *
 *   1) SDF：sdRoundRect 给出每个像素到圆角矩形边缘的有符号距离。
 *      法线用 SDF 梯度（中心差分）反推，所以圆角处方向是连续过渡的，不会跳变。
 *
 *   2) 倒角折射（这是"像玻璃"的全部秘密）：
 *        x = 1 - depth / band           // depth = -sd，越贴边越接近 1
 *        d = (1 - sqrt(1 - x²)) * amount
 *      注意这个圆弧函数——它在 x→1（贴边）处导数无穷大，所以最外一圈位移极陡，
 *      往里立刻变缓。这就是玻璃边缘那圈"被压扁的倒影"。
 *      上一版用的 smoothstep(1-depth/band) 是 S 形曲线、两头都平，
 *      所以边缘看起来是"糊过去的"而不是"折过去的"——差别就在这一点。
 *
 *   3) 位移方向 = SDF 法线（向内）；depthEffect 打开时再叠一个指向中心的单位向量，
 *      面板就成了一块凸透镜，而不是"四条边各自弯一下"。
 *
 *   4) 色散：intensity = disp * (q.x*q.y)/(halfX*halfY)，中心为 0、四角最强，
 *      7 个采样点按 R/O/Y/G/C/B/P 排开，权重 1/3.5、1/7、1/3（三通道各自总和为 1）。
 *      所以彩边只在四个角上明显，四条边中间是干净的。
 *
 *   5) 高光：贴边 0.5dp 的一条细描边，亮度 = |dot(法线, 光向)|^falloff，
 *      没有常数底 —— 有底整圈都会亮，看起来像霓虹灯管；四边亮、四角暗才是"受光的边"。
 *
 *   6) 内阴影：把 SDF 往下偏移后取内侧暗带，只在底边压暗，配合顶部高光读出玻璃厚度；
 *      外阴影只有全屏层（GlassCards）能画。
 *
 * 采样：13 点圆盘模糊 + 7 点色散，单帧一次性渲染（不动时 GPU 占用为 0）。
 * 参数一律由 Java 侧按 dp 乘 k=min(density,2)（见 GlassStyle）。
 */
final class GlassShader {

    private GlassShader() {
    }

    /** 顶点：全屏三角带，输出面板局部坐标（左上原点，y 向下）。 */
    static final String VERTEX =
            "attribute vec2 aPos;\n" +
            "varying vec2 vLocal;\n" +
            "void main() {\n" +
            "    vLocal = vec2((aPos.x + 1.0) * 0.5, (1.0 - aPos.y) * 0.5);\n" +
            "    gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    /** 圆角矩形 SDF。p 相对中心，b 半宽高，r 圆角。 */
    private static final String SD =
            "float sdRoundRect(vec2 p, vec2 b, float r) {\n" +
            "    vec2 q = abs(p) - (b - vec2(r));\n" +
            "    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n";

    /* 注意静态初始化顺序：LIB 必须在 FRAGMENT 之前声明，否则拼进去的是 null */
    static final String LIB = buildLib();

    static final String FRAGMENT =
            "precision highp float;\n" +
            "varying vec2 vLocal;\n" +
            "uniform vec4  uCapRect;\n" +
            "uniform float uRadius;\n" +
            "uniform float uBand;\n" +
            "uniform float uRefract;\n" +
            "uniform float uDepth;\n" +
            "uniform float uDisp;\n" +
            "uniform float uBlur;\n" +
            "uniform float uRimWidth;\n" +
            "uniform float uRim;\n" +
            "uniform float uFalloff;\n" +
            "uniform vec3  uTint;\n" +
            "uniform float uTintAmount;\n" +
            "uniform vec2  uLight;\n" +
            "uniform float uSat;\n" +
            "uniform float uInner;\n" +
            "uniform float uInnerAmount;\n" +
            "uniform float uZoom;\n" +
            LIB +
            "void main() {\n" +
            "    vec2 p = vLocal * uSize;\n" +
            "    vec2 halfSize = uSize * 0.5;\n" +
            "    vec2 q = p - halfSize;\n" +
            "    float sd = sdRoundRect(q, halfSize, uRadius);\n" +
            "\n" +
            // TextureView 和面板等大，外面没有余量，阴影交给 View 的 elevation
            "    if (sd > 0.5) discard;\n" +
            "    float a = clamp(0.5 - sd, 0.0, 1.0);\n" +
            "    if (a <= 0.0) discard;\n" +
            "\n" +
            "    vec2 sp = halfSize + q * (1.0 - uZoom);\n" +
            "    vec2 uvBase = mix(uCapRect.xy, uCapRect.zw, sp / max(uSize, vec2(1.0)));\n" +
            "    vec2 texel = (uCapRect.zw - uCapRect.xy) / max(uSize, vec2(1.0));\n" +
            "\n" +
            "    vec3 col = glassSurface(q, halfSize, uRadius, uvBase, texel,\n" +
            "                            vec4(uBlur, uRefract, uBand, uDepth),\n" +
            "                            vec4(uDisp, uRimWidth, uRim, uFalloff),\n" +
            "                            vec4(uTintAmount, uSat, uInner, uInnerAmount),\n" +
            "                            uTint, uLight);\n" +
            "\n" +
            "    gl_FragColor = vec4(col * a, a);\n" +
            "}\n";

    /* ==================================================================
     * 公共玻璃数学：两个 fragment（单块 / 多块）共用同一份，改一处两边同时生效
     * ================================================================== */

    private static String buildLib() {
        StringBuilder b = new StringBuilder();

        b.append("uniform sampler2D uTex;\n");
        b.append("uniform vec2 uSize;\n");
        b.append(SD);
        b.append("\n");

        /* ---------- 法线：SDF 梯度 = 指向外部的单位向量 ---------- */
        b.append("vec2 sdfNormal(vec2 q, vec2 b, float r) {\n");
        b.append("    float e = 0.75;\n");
        b.append("    float dx = sdRoundRect(q + vec2(e, 0.0), b, r) - sdRoundRect(q - vec2(e, 0.0), b, r);\n");
        b.append("    float dy = sdRoundRect(q + vec2(0.0, e), b, r) - sdRoundRect(q - vec2(0.0, e), b, r);\n");
        b.append("    vec2 g = vec2(dx, dy);\n");
        b.append("    float len = length(g);\n");
        b.append("    if (len < 0.0001) return vec2(0.0, 0.0);\n");
        b.append("    return g / len;\n");
        b.append("}\n");
        b.append("\n");

        /* ---------- Golden-angle poisson-disc 16 点模糊 ----------
         * 参考 Liquid Glass HTML 引擎 generateGaussianDisc(16) 的实现。
         * 黄金角 ≈ 137.508°（π(3-√5)/2），点的极角 i*goldenAngle，极径 √((i+0.5)/N) * R，
         * 权重 exp(-0.5 * r²)。比"圆环+十字"各向同性好得多，不会在模糊大半径高对比内容时
         * 出现 8 个方向的"八爪鱼残影"——真正的磨砂感。
         */
        b.append("vec3 sampleSoft(vec2 uv, vec2 bl) {\n");
        // 16 点 golden-angle poisson-disc（参考 Liquid Glass HTML 引擎），maxRadius=1 归一化。
        b.append("    vec3 c = vec3(0.0);\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.176777,  0.000000) * bl).rgb * 0.24791448;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.225772,  0.206826) * bl).rgb * 0.18713567;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.034558, -0.393771) * bl).rgb * 0.14125741;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.284571,  0.371173) * bl).rgb * 0.10662669;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.522223, -0.092374) * bl).rgb * 0.08048605;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.494695, -0.314685) * bl).rgb * 0.06075406;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.165466,  0.615525) * bl).rgb * 0.04585957;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.315561, -0.607594) * bl).rgb * 0.03461662;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.684642,  0.250030) * bl).rgb * 0.02612999;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.712256,  0.294009) * bl).rgb * 0.01972395;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.343354, -0.733729) * bl).rgb * 0.01488842;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.253730,  0.808932) * bl).rgb * 0.01123837;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.764746, -0.443186) * bl).rgb * 0.00848317;\n");
        b.append("    c += texture2D(uTex, uv + vec2( 0.897134, -0.197232) * bl).rgb * 0.00640343;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.547507,  0.778772) * bl).rgb * 0.00483356;\n");
        b.append("    c += texture2D(uTex, uv + vec2(-0.126487, -0.976090) * bl).rgb * 0.00364856;\n");
        b.append("    return c;\n");
        b.append("}\n");
        b.append("\n");

        /* ---------- 主函数：一块玻璃的表面颜色 ----------
         * 参数打包成 vec4 传：部分老驱动对函数形参个数有限制（曾经踩过 >16 直接编译失败），
         * 打包后是 10 个，所有 ES2 设备都吃得下。
         *   lens = (模糊, 折射量, 折射带, depthEffect)
         *   surf = (色散, 白边宽, 白边强度, 白边衰减)
         *   tone = (底色占比, 饱和度, 内阴影半径, 内阴影强度)
         */
        b.append("vec3 glassSurface(vec2 q, vec2 halfSize, float rad, vec2 uvBase, vec2 texel,\n");
        b.append("                  vec4 lens, vec4 surf, vec4 tone, vec3 tint, vec2 light) {\n");
        b.append("    float blurPx = lens.x;\n");
        b.append("    float refractPx = lens.y;\n");
        b.append("    float bandPx = lens.z;\n");
        b.append("    float depthFx = lens.w;\n");
        b.append("    float disp = surf.x;\n");
        b.append("    float rimW = surf.y;\n");
        b.append("    float rimAmt = surf.z;\n");
        b.append("    float falloff = surf.w;\n");
        b.append("    float tintAmt = tone.x;\n");
        b.append("    float sat = tone.y;\n");
        b.append("    float innerPx = tone.z;\n");
        b.append("    float innerAmt = tone.w;\n");
        b.append("\n");
        b.append("    float sd = sdRoundRect(q, halfSize, rad);\n");
        b.append("    float depth = max(-sd, 0.0);\n");
        b.append("    vec2 n = sdfNormal(q, halfSize, rad);\n");
        b.append("\n");
        // 倒角：贴边处位移最陡，band 深度处归零
        b.append("    float x = clamp(1.0 - depth / max(bandPx, 0.5), 0.0, 1.0);\n");
        b.append("    float d = (1.0 - sqrt(max(1.0 - x * x, 0.0))) * refractPx;\n");
        b.append("\n");
        // 方向：法线；depthEffect 再叠一层朝中心的分量
        b.append("    vec2 dir = n;\n");
        b.append("    if (depthFx > 0.001) {\n");
        b.append("        float lp = length(q);\n");
        b.append("        if (lp > 0.5) dir = normalize(n + depthFx * q / lp);\n");
        b.append("    }\n");
        b.append("\n");
        b.append("    vec2 bl = texel * blurPx * 0.85;\n");
        b.append("    vec2 base = uvBase - dir * d * texel;   // 向内偏 → 边缘被压缩\n");
        b.append("    vec3 col;\n");
        b.append("\n");
        // 色散：7 点光谱，强度 ∝ (x·y)
        b.append("    float di = disp * (q.x * q.y) / max(halfSize.x * halfSize.y, 1.0);\n");
        b.append("    if (disp > 0.002 && abs(d) > 0.05) {\n");
        b.append("        vec2 off = dir * d * di * texel;\n");
        b.append("        vec3 c1 = sampleSoft(base + off, bl);\n");
        b.append("        vec3 c2 = sampleSoft(base + off * 0.6667, bl);\n");
        b.append("        vec3 c3 = sampleSoft(base + off * 0.3333, bl);\n");
        b.append("        vec3 c4 = sampleSoft(base, bl);\n");
        b.append("        vec3 c5 = sampleSoft(base - off * 0.3333, bl);\n");
        b.append("        vec3 c6 = sampleSoft(base - off * 0.6667, bl);\n");
        b.append("        vec3 c7 = sampleSoft(base - off, bl);\n");
        b.append("        col.r = c1.r / 3.5 + c2.r / 3.5 + c3.r / 3.5 + c7.r / 7.0;\n");
        b.append("        col.g = c2.g / 7.0 + c3.g / 3.5 + c4.g / 3.5 + c5.g / 3.5;\n");
        b.append("        col.b = c5.b / 3.0 + c6.b / 3.0 + c7.b / 3.0;\n");
        b.append("    } else {\n");
        b.append("        col = sampleSoft(base, bl);\n");
        b.append("    }\n");
        b.append("\n");
        // vibrancy：提饱和，不是降饱和
        b.append("    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));\n");
        b.append("    col = mix(vec3(luma), col, sat);\n");
        b.append("    col = mix(col, tint, tintAmt);\n");
        b.append("\n");
        // 内阴影：SDF 向下偏移后取内侧暗带，只在底边出现，给厚度
        b.append("    if (innerAmt > 0.001) {\n");
        b.append("        float offY = innerPx * 0.35;\n");
        b.append("        float sdSh = sdRoundRect(q + vec2(0.0, offY), halfSize, rad);\n");
        b.append("        float sh = smoothstep(0.0, max(innerPx, 1.0), max(sdSh, 0.0));\n");
        b.append("        col *= 1.0 - innerAmt * sh;\n");
        b.append("    }\n");
        b.append("\n");
        // 高光：0.5dp 细描边 + 方向项，无常数底（有底就成霓虹圈了）
        b.append("    float rim = 1.0 - smoothstep(0.0, max(rimW, 0.5), depth);\n");
        b.append("    float lit = pow(abs(dot(n, normalize(light))), max(falloff, 0.1));\n");
        b.append("    col += rim * rimAmt * lit;\n");
        b.append("    return col;\n");
        b.append("}\n");

        return b.toString();
    }
}
