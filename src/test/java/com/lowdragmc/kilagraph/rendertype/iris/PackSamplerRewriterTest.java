package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.iris.PackSamplerRewriter.Redirect;
import com.lowdragmc.kilagraph.rendertype.iris.PackSamplerRewriter.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the pack-source rewrites; ported from KilaGraph 26.3's IrisShaderInjectorTest. */
class PackSamplerRewriterTest {

    private static final Map<Role, String> ALL = Map.of(
            Role.ALBEDO, "kgv_albedo",
            Role.NORMALS, "kgv_normals",
            Role.SPECULAR, "kgv_specular");

    private static final String PACK_FSH = """
            #version 330 core
            #extension GL_ARB_shader_texture_lod : enable

            uniform sampler2D gtexture;
            in vec2 texcoord;
            out vec4 fragColor;

            vec3 helper() {
                return texture(gtexture, texcoord).rgb;
            }

            void main() {
                vec4 col = texture(gtexture, texcoord);
                fragColor = vec4(helper() * col.rgb, col.a);
            }
            """;

    private static final String PBR_PACK_FSH = """
            #version 330 core
            uniform sampler2D tex;
            uniform sampler2D normals;
            uniform sampler2D specular;
            in vec2 texcoord;
            out vec4 fragData[3];
            void main() {
                fragData[0] = texture(tex, texcoord);
                fragData[1] = texture(normals, texcoord);
                fragData[2] = texture(specular, texcoord);
            }
            """;

    @Test
    void rewritesEveryAlbedoRead() {
        Redirect r = PackSamplerRewriter.redirect(PACK_FSH, ALL);
        assertEquals(0, count(r.source(), "texture(gtexture,"), "no pack read of gtexture left");
        assertEquals(2, count(r.source(), "kgv_albedo(texcoord)"));
        assertEquals(2, r.sites(Role.ALBEDO));
        assertEquals(0, r.sites(Role.NORMALS));
        assertEquals(0, r.sites(Role.SPECULAR));
        assertEquals(2, r.total());
    }

    @Test
    void reportsEveryRequestedRoleEvenWithoutReads() {
        Redirect r = PackSamplerRewriter.redirect(PACK_FSH, ALL);
        assertEquals(Map.of(Role.ALBEDO, 2, Role.NORMALS, 0, Role.SPECULAR, 0), r.sites());
    }

    @Test
    void rewritesAllThreeRoles() {
        Redirect r = PackSamplerRewriter.redirect(PBR_PACK_FSH, ALL);
        assertTrue(r.source().contains("fragData[0] = kgv_albedo(texcoord);"));
        assertTrue(r.source().contains("fragData[1] = kgv_normals(texcoord);"));
        assertTrue(r.source().contains("fragData[2] = kgv_specular(texcoord);"));
        assertEquals(Map.of(Role.ALBEDO, 1, Role.NORMALS, 1, Role.SPECULAR, 1), r.sites());
    }

    @Test
    void leavesRolesNotAskedFor() {
        Redirect r = PackSamplerRewriter.redirect(PBR_PACK_FSH, Map.of(Role.ALBEDO, "kgv_albedo"));
        assertTrue(r.source().contains("texture(normals, texcoord)"));
        assertTrue(r.source().contains("texture(specular, texcoord)"));
        assertEquals(Map.of(Role.ALBEDO, 1), r.sites());
    }

    @Test
    void sourceWithoutReadsIsReturnedAsIs() {
        String basic = """
                #version 330 core
                out vec4 fragColor;
                void main() { fragColor = vec4(1.0); }
                """;
        Redirect r = PackSamplerRewriter.redirect(basic, ALL);
        assertSame(basic, r.source());
        assertEquals(0, r.total());
    }

    @Test
    void noFunctionsMeansNoChange() {
        Redirect r = PackSamplerRewriter.redirect(PACK_FSH, Map.of());
        assertSame(PACK_FSH, r.source());
        assertTrue(r.sites().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"gtexture", "tex", "gcolor"})
    void everyAlbedoSpelling(String sampler) {
        Redirect r = PackSamplerRewriter.redirect("void main() { c = texture(" + sampler + ", uv); }", ALL);
        assertEquals("void main() { c = kgv_albedo(uv); }", r.source());
        assertEquals(1, r.sites(Role.ALBEDO));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "texture(gtexture, uv)                       | kgv_albedo(uv)",
            "texture2D(gtexture, uv)                     | kgv_albedo(uv)",
            "texture(gtexture, uv, -1.0)                 | kgv_albedo(uv, -1.0)",
            "textureLod(gtexture, uv, 0.0)               | kgv_albedo(uv, 0.0)",
            "texture2DLod(specular, uv, 0)               | kgv_specular(uv, 0)",
            "textureGrad(normals, uv, dx, dy)            | kgv_normals(uv, dx, dy)",
            "texture2DGrad(normals, uv, dx, dy)          | kgv_normals(uv, dx, dy)",
            "textureGradARB(gtexture, uv, dx, dy)        | kgv_albedo(uv, dx, dy)",
            "texture2DGradARB(gtexture, uv, vec2(0.0), vec2(0.0)) | kgv_albedo(uv, vec2(0.0), vec2(0.0))",
            "texture ( gtexture ,uv)                     | kgv_albedo(uv)",
            "texture(gtexture,uv).rgb                    | kgv_albedo(uv).rgb",
            "texture(tex, texcoord * 0.5 + vec2(f(a, b))) | kgv_albedo(texcoord * 0.5 + vec2(f(a, b)))",
            "texelFetch(gtexture, ivec2(0), 0)           | kgv_albedo(ivec2(0), 0)",
            "texelFetchOffset(tex, c, 0, ivec2(1))       | kgv_albedo(c, 0, ivec2(1))",
            "textureOffset(gtexture, uv, ivec2(1))       | kgv_albedo(uv, ivec2(1))",
            "textureLodOffset(normals, uv, 0.0, ivec2(1)) | kgv_normals(uv, 0.0, ivec2(1))",
            "textureGradOffset(specular, uv, dx, dy, o)  | kgv_specular(uv, dx, dy, o)",
            "textureProj(gtexture, uvw)                  | kgv_albedo(uvw)",
            "textureProjLod(gtexture, uvw, 0.0)          | kgv_albedo(uvw, 0.0)",
            "textureProjGradOffset(tex, p, dx, dy, o)    | kgv_albedo(p, dx, dy, o)",
            "textureGather(gtexture, uv)                 | kgv_albedoGather(uv)",
            "textureGatherOffset(tex, uv, o, 2)          | kgv_albedoGather(uv, o, 2)",
    })
    void everyCallForm(String read, String expected) {
        Redirect r = PackSamplerRewriter.redirect("c = " + read + ";", ALL);
        assertEquals("c = " + expected + ";", r.source());
        assertEquals(1, r.total());
    }

    @Test
    void multiLineCall() {
        Redirect r = PackSamplerRewriter.redirect("c = texture(\n    gtexture,\n    uv);", ALL);
        assertEquals("c = kgv_albedo(uv);", r.source());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "textureSize(gtexture, 0)",
            "textureQueryLod(gtexture, uv)",
            "sampleIt(gtexture, uv)",
            "my_texture(gtexture, uv)",
            "mytexture(gtexture, uv)",
            "s.texture(gtexture, uv)",
            "texture(gtexture2, uv)",
            "texture(texcoord, uv)",
            "texture(colortex0, uv)",
    })
    void formsNotRecognised(String read) {
        String source = "c = " + read + ";";
        Redirect r = PackSamplerRewriter.redirect(source, ALL);
        assertSame(source, r.source());
        assertEquals(0, r.total());
    }

    @Test
    void wordBoundaryKeepsTexcoordIntact() {
        String pack = """
                uniform sampler2D tex;
                in vec2 texcoord;
                void main() { c = texture(tex, texcoord); }
                """;
        Redirect r = PackSamplerRewriter.redirect(pack, ALL);
        assertTrue(r.source().contains("kgv_albedo(texcoord)"));
        assertTrue(r.source().contains("in vec2 texcoord;"));
        assertTrue(r.source().contains("uniform sampler2D tex;"));
    }

    @Test
    void readsInCommentsAreNotRewrittenOrCounted() {
        String pack = """
                // c = texture(gtexture, uv);
                /* old: texture(normals, uv)
                   texture(specular, uv) */
                void main() { c = texture(gtexture, uv); } // texture(gtexture, uv2)
                """;
        Redirect r = PackSamplerRewriter.redirect(pack, ALL);
        assertEquals(1, r.total());
        assertTrue(r.source().contains("// c = texture(gtexture, uv);"));
        assertTrue(r.source().contains("/* old: texture(normals, uv)"));
        assertTrue(r.source().contains("texture(specular, uv) */"));
        assertTrue(r.source().contains("{ c = kgv_albedo(uv); } // texture(gtexture, uv2)"));
    }

    @Test
    void injectPlacesDeclarationsAfterTheDirectivesAndDefinitionsAtTheEnd() {
        String out = PackSamplerRewriter.inject(PACK_FSH, "uniform sampler2D kgv_tex;\n", "vec4 kgv_def() { return vec4(0.0); }\n");
        int extension = out.indexOf("#extension");
        int declaration = out.indexOf("uniform sampler2D kgv_tex;");
        int firstPackCode = out.indexOf("uniform sampler2D gtexture;");
        assertTrue(extension >= 0 && declaration > extension, "declarations go after #version/#extension");
        assertTrue(declaration < firstPackCode, "declarations go before the pack's first code");
        assertTrue(out.endsWith("vec4 kgv_def() { return vec4(0.0); }\n"));
    }

    @Test
    void headerSkipsDirectivesCommentsAndBlankLines() {
        String source = """
                #version 330 core
                // generated by Iris
                /* a block comment
                   between directives */
                #extension GL_ARB_explicit_attrib_location : enable

                #define IRIS_TAG 1
                    uniform float a;
                """;
        String out = PackSamplerRewriter.insertAfterHeader(source, "X;");
        assertTrue(out.contains("#define IRIS_TAG 1\nX;\n    uniform float a;"), out);
    }

    @Test
    void headerInsertsAfterACommentOnTheFirstCodeLine() {
        String out = PackSamplerRewriter.insertAfterHeader("#version 330 core\n/* note */ uniform float a;\n", "X;");
        assertEquals("#version 330 core\n/* note */ X;\nuniform float a;\n", out);
    }

    @Test
    void headerHandlesCrlf() {
        String out = PackSamplerRewriter.insertAfterHeader("#version 330 core\r\n#extension A : enable\r\nvoid main() {}\r\n", "X;");
        assertEquals("#version 330 core\r\n#extension A : enable\r\nX;\nvoid main() {}\r\n", out);
    }

    @Test
    void headerOnlySourceGetsTheTextAppended() {
        assertEquals("#version 330 core\nX;\n", PackSamplerRewriter.insertAfterHeader("#version 330 core", "X;"));
        assertEquals("#version 330 core\nX;\n", PackSamplerRewriter.insertAfterHeader("#version 330 core\n", "X;"));
    }

    @Test
    void sourceWithoutDirectivesGetsTheTextFirst() {
        assertEquals("X;\nvoid main() {}\n", PackSamplerRewriter.insertAfterHeader("void main() {}\n", "X;"));
    }

    @Test
    void overloadsCoverEveryRewrittenArity() {
        String decls = PackSamplerRewriter.forwardDeclarations("kgv_albedo");
        assertTrue(decls.contains("vec4 kgv_albedo(vec2 kgv_uv);"));
        assertTrue(decls.contains("vec4 kgv_albedo(vec2 kgv_uv, float kgv_lodOrBias);"));
        assertTrue(decls.contains("vec4 kgv_albedo(vec2 kgv_uv, vec2 kgv_dx, vec2 kgv_dy);"));
        assertTrue(decls.contains("vec4 kgv_albedo(ivec2 kgv_texel, int kgv_lod);"));
        assertTrue(decls.contains("vec4 kgv_albedo(vec4 kgv_p, float kgv_lod, ivec2 kgv_offset);"));
        assertTrue(decls.contains("vec4 kgv_albedoGather(vec2 kgv_uv, ivec2 kgv_offset, int kgv_comp);"));
        String overloads = PackSamplerRewriter.argumentOverloads("kgv_albedo");
        assertTrue(overloads.contains("vec4 kgv_albedo(vec2 kgv_uv, float kgv_lodOrBias) { return kgv_albedo(kgv_uv); }"));
        assertTrue(overloads.contains("vec4 kgv_albedo(vec2 kgv_uv, vec2 kgv_dx, vec2 kgv_dy) { return kgv_albedo(kgv_uv); }"));
        assertTrue(overloads.contains("vec4 kgv_albedo(vec3 kgv_p) { return kgv_albedo(kgv_p.xy / kgv_p.z); }"));
        assertTrue(overloads.contains("vec4 kgv_albedoGather(vec2 kgv_uv, int kgv_comp) { return vec4(kgv_albedo(kgv_uv)[kgv_comp]); }"));
        assertFalse(overloads.contains("vec4 kgv_albedo(vec2 kgv_uv) {"), "the base form is the caller's");
    }

    @Test
    void everyDeclaredFormIsDefinedAndNoFormTwice() {
        List<String> declared = PackSamplerRewriter.forwardDeclarations("f").lines()
                .map(line -> line.substring(0, line.length() - 1)).toList();
        List<String> defined = PackSamplerRewriter.argumentOverloads("f").lines()
                .map(line -> line.substring(0, line.indexOf(" {"))).toList();
        // the parameter types alone decide a call, so they must differ from form to form
        List<String> signatures = declared.stream()
                .map(d -> d.substring(0, d.indexOf('(')) + d.substring(d.indexOf('(')).replaceAll(" kgv_\\w+", ""))
                .toList();
        assertEquals(signatures.size(), signatures.stream().distinct().count(), signatures.toString());
        assertTrue(declared.contains("vec4 f(vec2 kgv_uv)"));
        assertEquals(declared.size() - 1, defined.size(), "all but the base form are defined here");
        for (String form : defined) assertTrue(declared.contains(form), form);
    }

    private static final String SAMPLER_ARGUMENT_FSH = """
            #version 330 core
            uniform sampler2D gtexture;
            uniform sampler2D normals;
            in vec2 uv;
            vec4 pick(sampler2D sampler, vec2 coord, bool pom, float lod) {
            \tif (pom) {
            \t\treturn textureGrad(sampler, coord, vec2(0.0), vec2(0.0));
            \t} else {
            \t\treturn texture(sampler, coord, lod);
            \t}
            }
            void main() {
            \tvec4 albedo = pick(gtexture, uv, false, 0.0);
            \tvec4 normal = pick(normals, uv * 2.0, true, 0.0);
            }
            """;

    @Test
    void samplerPassedToAPackFunctionReadsThroughACopy() {
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(SAMPLER_ARGUMENT_FSH, List.of(Role.ALBEDO, Role.NORMALS));
        assertEquals(List.of("kgc_gtexture_0_pick <- pick", "kgc_normals_0_pick <- pick"), forwarded.clones());
        String source = forwarded.source();
        assertTrue(source.contains("vec4 albedo = kgc_gtexture_0_pick(uv, false, 0.0);"), source);
        assertTrue(source.contains("vec4 normal = kgc_normals_0_pick(uv * 2.0, true, 0.0);"), source);
        assertTrue(source.contains("vec4 kgc_gtexture_0_pick(vec2 coord, bool pom, float lod) {"), source);
        assertTrue(source.contains("return texture(gtexture, coord, lod);"), source);
        assertTrue(source.contains("return textureGrad(normals, coord, vec2(0.0), vec2(0.0));"), source);
        // the original stays, unchanged, before its copies
        assertTrue(source.indexOf("vec4 pick(sampler2D sampler") < source.indexOf("kgc_gtexture_0_pick(vec2"));
        assertTrue(source.contains("return texture(sampler, coord, lod);"));

        Redirect r = PackSamplerRewriter.redirect(source, ALL);
        assertEquals(2, r.sites(Role.ALBEDO));
        assertEquals(2, r.sites(Role.NORMALS));
        assertTrue(PackSamplerRewriter.residualReads(r.source(), List.of(Role.ALBEDO, Role.NORMALS)).isEmpty());
    }

    @Test
    void samplerHandedOnThroughSeveralFunctionsIsFollowed() {
        String source = """
                uniform sampler2D tex;
                float inner(sampler2D s, vec2 c) { return texture(s, c).a; }
                float outer(vec2 c, sampler2D t) { return inner(t, c) * 2.0; }
                void main() { float a = outer(uv, tex); }
                """;
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(source, List.of(Role.ALBEDO));
        assertEquals(List.of("kgc_tex_1_outer <- outer", "kgc_tex_0_inner <- inner"), forwarded.clones());
        assertTrue(forwarded.source().contains("float a = kgc_tex_1_outer(uv);"), forwarded.source());
        assertTrue(forwarded.source().contains("float kgc_tex_1_outer(vec2 c) { return kgc_tex_0_inner(c) * 2.0; }"),
                forwarded.source());
        assertTrue(forwarded.source().contains("float kgc_tex_0_inner(vec2 c) { return texture(tex, c).a; }"),
                forwarded.source());
    }

    @Test
    void callInsideAnotherCallsArgumentsIsForwardedToo() {
        String source = """
                uniform sampler2D tex;
                vec4 f(sampler2D s, vec4 x) { return texture(s, x.xy) + x; }
                void main() { vec4 a = f(tex, f(tex, vec4(0.0))); }
                """;
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(source, List.of(Role.ALBEDO));
        assertTrue(forwarded.source().contains("vec4 a = kgc_tex_0_f(kgc_tex_0_f(vec4(0.0)));"), forwarded.source());
        assertEquals(1, forwarded.clones().size());
    }

    @Test
    void prototypeGetsTheCopysPrototype() {
        String source = """
                uniform sampler2D tex;
                vec4 f(sampler2D s, vec2 c);
                void main() { vec4 a = f(tex, uv); }
                vec4 f(sampler2D s, vec2 c) { return texture(s, c); }
                """;
        String out = PackSamplerRewriter.forwardSamplerArguments(source, List.of(Role.ALBEDO)).source();
        assertTrue(out.indexOf("vec4 kgc_tex_0_f(vec2 c);") < out.indexOf("void main()"), out);
        assertTrue(out.contains("vec4 kgc_tex_0_f(vec2 c) { return texture(tex, c); }"), out);
    }

    @Test
    void functionsWithArraysAndParenthesesInTheirSignatureAreCopied() {
        String source = """
                uniform sampler2D tex;
                vec3[2] pair(sampler2D s, vec2 c) { return vec3[2](texture(s, c).rgb, vec3(0.0)); }
                float sum(sampler2D s, float weights[(2 + 1)], vec2 c) { return texture(s, c).a * weights[0]; }
                void main() { vec3[2] p = pair(tex, uv); float a = sum(tex, w, uv); }
                """;
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(source, List.of(Role.ALBEDO));
        String out = forwarded.source();
        assertTrue(out.contains("vec3[2] kgc_tex_0_pair(vec2 c) { return vec3[2](texture(tex, c).rgb"), out);
        assertTrue(out.contains("float kgc_tex_0_sum(float weights[(2 + 1)], vec2 c) { return texture(tex, c).a"), out);
        assertTrue(out.contains("p = kgc_tex_0_pair(uv); float a = kgc_tex_0_sum(w, uv);"), out);
    }

    @Test
    void callsAtFileScopeAreThoseOutsideEveryFunction() {
        List<String> functions = List.of("kgv_albedo", "kgv_normals");
        assertTrue(PackSamplerRewriter.callsAtFileScope("vec4 a = kgv_normals (uv);\nvoid main() {}\n", functions));
        assertFalse(PackSamplerRewriter.callsAtFileScope("""
                // vec4 a = kgv_albedo(uv);
                vec4 b = my_kgv_albedo(uv);
                void main() { if (b.a > 0.0) { b = kgv_albedo(uv); } b += kgv_normals(uv); }
                """, functions));
    }

    @Test
    void overloadedFunctionsAndOtherSamplersAreLeftAlone() {
        String source = """
                uniform sampler2D tex;
                uniform sampler2D colortex0;
                vec4 f(sampler2D s, vec2 c) { return texture(s, c); }
                vec4 f(sampler2D s, vec3 c) { return texture(s, c.xy); }
                vec4 g(sampler2D s, vec2 c) { return texture(s, c); }
                void main() { vec4 a = f(tex, uv) + g(colortex0, uv); }
                """;
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(source, List.of(Role.ALBEDO));
        assertSame(source, forwarded.source());
        assertTrue(forwarded.clones().isEmpty());
        assertEquals(Map.of("f(tex)", 1), PackSamplerRewriter.residualReads(source, List.of(Role.ALBEDO)));
    }

    // shapes from real packs: a filter whose parameter is named like the albedo sampler and is called with other
    // textures too, a helper handing that parameter on, and locals named like a sampler
    private static final String SHADOWING_FSH = """
            uniform sampler2D tex;
            uniform sampler2D specular;
            uniform sampler2D gaux2;
            vec4 bicubic(in sampler2D tex, in vec2 coord) {
            \tvec2 res = vec2(textureSize(tex, 0));
            \treturn texture(tex, coord * res);
            }
            vec3 rain(sampler2D tex, vec2 uv) { return texture(tex, uv).rgb; }
            vec3 rainTwice(sampler2D tex, vec2 uv) { return rain(tex, uv) + rain(tex, uv * 2.0); }
            float ggx(float d) {
            \tfloat specular = d * 2.0;
            \tspecular = specular / (1.0 + specular);
            \treturn specular;
            }
            void main() {
            \tvec4 tex = texture(tex, uv);
            \ttex.rgb *= 2.0;
            \tvec4 a = bicubic(tex, uv);
            \tvec4 b = bicubic(gaux2, uv);
            \tvec3 n = rainTwice(gaux2, uv);
            \tvec4 s = texture(specular, uv);
            }
            """;

    @Test
    void parametersAndLocalsNamedLikeASamplerAreNotIt() {
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(SHADOWING_FSH, List.of(Role.ALBEDO, Role.SPECULAR));
        // bicubic(tex, uv) in main passes the local vec4 tex, not the sampler; rainTwice's rain(tex, ...) its parameter
        assertTrue(forwarded.clones().isEmpty(), forwarded.clones().toString());

        Redirect r = PackSamplerRewriter.redirect(forwarded.source(), ALL);
        String out = r.source();
        assertTrue(out.contains("\treturn texture(tex, coord * res);"), out);
        assertTrue(out.contains("return texture(tex, uv).rgb;"), out);
        // the initializer is before the local's scope, so its read is still the uniform's
        assertTrue(out.contains("vec4 tex = kgv_albedo(uv);"), out);
        assertTrue(out.contains("vec4 s = kgv_specular(uv);"), out);
        assertEquals(1, r.sites(Role.ALBEDO));
        assertEquals(1, r.sites(Role.SPECULAR));
        assertEquals(Map.of(), PackSamplerRewriter.residualReads(out, List.of(Role.ALBEDO, Role.SPECULAR)));
    }

    @Test
    void parameterNamedLikeTheSamplerIsCopiedWhenCalledWithIt() {
        String source = """
                uniform sampler2D tex;
                uniform sampler2D gaux2;
                vec4 bicubic(in sampler2D tex, in vec2 coord) { return texture(tex, coord); }
                void main() { vec4 a = bicubic(tex, uv) + bicubic(gaux2, uv); }
                """;
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(source, List.of(Role.ALBEDO));
        assertEquals(List.of("kgc_tex_0_bicubic <- bicubic"), forwarded.clones());
        Redirect r = PackSamplerRewriter.redirect(forwarded.source(), ALL);
        assertTrue(r.source().contains("vec4 bicubic(in sampler2D tex, in vec2 coord) { return texture(tex, coord); }"),
                r.source());
        assertTrue(r.source().contains("vec4 kgc_tex_0_bicubic(in vec2 coord) { return kgv_albedo(coord); }"),
                r.source());
        assertTrue(r.source().contains("vec4 a = kgc_tex_0_bicubic(uv) + bicubic(gaux2, uv);"), r.source());
    }

    @Test
    void injectedFunctionsAreNotRewrittenThemselves() {
        Redirect r = PackSamplerRewriter.redirect(PACK_FSH, ALL);
        String out = PackSamplerRewriter.inject(r.source(), PackSamplerRewriter.forwardDeclarations("kgv_albedo"),
                "vec4 kgv_albedo(vec2 kgv_uv) { return texture(gtexture, kgv_uv); }\n");
        assertEquals(1, count(out, "texture(gtexture,"), "only the injected definition still reads gtexture");
    }

    @Test
    void residualReadsCountWhatTheRewriteLeftButNotSizeQueriesOrDeclarations() {
        String source = """
                #version 330 core
                uniform sampler2D tex;
                uniform sampler2D normals;
                // texelFetch(tex, ivec2(0), 0)
                vec2 atlas = vec2(textureSize(tex, 0));
                vec4 a = texture2D(tex, uv);
                vec4 b = texelFetch(tex, ivec2(0), 0);
                vec4 c = textureOffset(normals, uv, ivec2(1));
                vec4 d = sampleTwice(uv, tex);
                vec4 e = vec4(textureQueryLod(normals, uv), 0.0, 0.0);
                """;
        Redirect r = PackSamplerRewriter.redirect(source, ALL);
        assertEquals(Map.of("textureQueryLod(normals)", 1, "?(tex)", 1),
                PackSamplerRewriter.residualReads(r.source(), ALL.keySet()));
        assertEquals(Map.of(), PackSamplerRewriter.residualReads(r.source(), List.of(Role.SPECULAR)));
    }

    private static int count(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length())) count++;
        return count;
    }
}
