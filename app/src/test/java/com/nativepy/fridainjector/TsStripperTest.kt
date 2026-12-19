package com.nativepy.fridainjector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TsStripperTest {
    // compare semantically: the stripper targets meaning, not cosmetic spacing
    private fun norm(s: String) = s.replace(Regex("\\s+"), "")
    private fun same(expected: String, actual: String) = assertEquals(norm(expected), norm(actual))

    @Test fun stripsParamAndReturnTypes() {
        same("function add(a, b) { return a + b; }",
            TsStripper.strip("function add(a: number, b: number): number { return a + b; }"))
    }

    @Test fun stripsOptionalParam() {
        same("function f(a, b) {}", TsStripper.strip("function f(a: string, b?: number) {}"))
    }

    @Test fun stripsVarAnnotationAsCastAndNonNull() {
        same("const x = y;", TsStripper.strip("const x: Foo = y as Foo;"))
        same("foo.bar();", TsStripper.strip("foo!.bar();"))
    }

    @Test fun removesInterfaceTypeAndImportType() {
        val src = "import type { A } from 'm';\ninterface I { x: number; }\ntype T = { a: string };\nconsole.log(1);"
        same("console.log(1);", TsStripper.strip(src))
    }

    @Test fun preservesObjectLiteralColons() {
        same("send({ name: 'x', value: 42 });", TsStripper.strip("send({ name: 'x', value: 42 });"))
    }

    @Test fun preservesTernary() {
        same("const r = f(a ? b : c);", TsStripper.strip("const r = f(a ? b : c);"))
    }

    @Test fun leavesColonInsideStringAlone() {
        val out = TsStripper.strip("const u = \"http://x:1\"; function g(p: number) {}")
        assertTrue(out.contains("\"http://x:1\""))
        same("const u = \"http://x:1\"; function g(p) {}", out)
    }

    @Test fun rewritesEnumToObject() {
        same("const Color = Object.freeze({ Red: 0, Green: 1, Blue: 2, })",
            TsStripper.strip("enum Color { Red, Green, Blue }"))
    }

    @Test fun removesDecoratorsAndClassModifiersAndGenerics() {
        same("class Foo { bar() {} }", TsStripper.strip("@injectable()\nclass Foo { bar(): void {} }"))
        same("class A { x = 1; }", TsStripper.strip("class A { private readonly x: number = 1; }"))
        same("const fn = new NativeFunction(p, 'int', []);",
            TsStripper.strip("const fn = new NativeFunction<number>(p, 'int', []);"))
    }

    @Test fun leftoverTsFlagsWhatCannotBeStripped() {
        // things the stripper can't safely handle -> caller refuses instead of injecting bad JS
        assertTrue(TsStripper.leftoverTs(TsStripper.strip("class A { constructor(private x) {} }")) != null)
        assertTrue(TsStripper.leftoverTs(TsStripper.strip("abstract class A { abstract foo(): void; }")) != null)
        // clean output isn't flagged
        assertEquals(null, TsStripper.leftoverTs("const x = 1; function f(a) { return a; }"))
    }
}
