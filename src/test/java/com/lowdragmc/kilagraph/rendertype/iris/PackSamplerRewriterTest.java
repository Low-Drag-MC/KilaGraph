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
            "texelFetch(gtexture, ivec2(0), 0)",
            "textureOffset(gtexture, uv, ivec2(1))",
            "textureLodOffset(gtexture, uv, 0.0, ivec2(1))",
            "textureProj(gtexture, uvw)",
            "textureGather(gtexture, uv)",
            "textureSize(gtexture, 0)",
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
        String overloads = PackSamplerRewriter.argumentOverloads("kgv_albedo");
        assertTrue(overloads.contains("vec4 kgv_albedo(vec2 kgv_uv, float kgv_lodOrBias) { return kgv_albedo(kgv_uv); }"));
        assertTrue(overloads.contains("vec4 kgv_albedo(vec2 kgv_uv, vec2 kgv_dx, vec2 kgv_dy) { return kgv_albedo(kgv_uv); }"));
        assertFalse(overloads.contains("vec4 kgv_albedo(vec2 kgv_uv) {"), "the base form is the caller's");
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
                """;
        Redirect r = PackSamplerRewriter.redirect(source, ALL);
        assertEquals(Map.of("texelFetch(tex)", 1, "textureOffset(normals)", 1, "?(tex)", 1),
                PackSamplerRewriter.residualReads(r.source(), ALL.keySet()));
        assertEquals(Map.of(), PackSamplerRewriter.residualReads(r.source(), List.of(Role.SPECULAR)));
    }

    private static int count(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length())) count++;
        return count;
    }
}
