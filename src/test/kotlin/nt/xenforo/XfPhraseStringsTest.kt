package nt.xenforo

import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.resolve.reference.impl.PsiMultiReference
import nt.xenforo.php.XfPhpNameReference
import nt.xenforo.phrase.XfUnknownPhrasePhpInspection

class XfPhraseStringsTest : XfTestCase() {
    private var files = 0

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("src/addons/Demo/Test/addon.json", "{\"title\": \"Demo\"}")
        addOutputFile("phrases/demo_title.txt", "Demo title")
        addDataFile("phrases.xml", "<phrases><phrase title=\"save\" addon_id=\"XF\"><![CDATA[Save]]></phrase></phrases>")
    }

    fun testEntityColumnOptions() {
        assertPhrase("\$structure->columns = ['title' => ['type' => self::STR, 'required' => 'demo_ti<caret>tle']];")
        assertPhrase("\$structure->columns = ['title' => ['type' => self::STR, 'unique' => 'demo_ti<caret>tle']];")
        assertPhrase("\$structure->columns = ['title' => ['type' => self::STR, 'match' => ['#^[a-z]+\$#i', 'demo_ti<caret>tle']]];")
        assertPhrase("\$structure->columns['title'] = ['type' => self::STR, 'required' => 'demo_ti<caret>tle'];")
    }

    fun testChangedColumnOptions() {
        assertPhrase("\$structure->columns['title']['required'] = 'demo_ti<caret>tle';")
        assertPhrase("\$structure->columns['title']['unique'] = 'demo_ti<caret>tle';")
        assertPhrase("\$structure->columns['title']['match'] = ['alphanumeric', 'demo_ti<caret>tle'];")
    }

    fun testArrayValidatorColumns() {
        assertPhrase("return ['title' => ['type' => Entity::STR, 'required' => 'demo_ti<caret>tle']];")
        assertPhrase("\\XF::arrayValidator(['title' => ['type' => Entity::STR, 'match' => ['alphanumeric', 'demo_ti<caret>tle']]]);")
    }

    fun testAssertMethods() {
        assertPhrase("\$this->assertRecordExists('XF:User', \$id, null, 'demo_ti<caret>tle');")
        assertPhrase("\$this->assertRecordExistsByUnique('XF:User', \$id, 'username', null, 'demo_ti<caret>tle');")
        assertPhrase("\$this->assertViewableRecord('XF:User', \$id, [], 'demo_ti<caret>tle');")
        assertPhrase("\$this->assertViewableApiRecord('XF:User', \$id, [], 'demo_ti<caret>tle');")
        assertPhrase("\$this->assertRecordExists('XF:User', \$id, phraseKey: 'demo_ti<caret>tle');")
    }

    fun testAssertWrappers() {
        myFixture.addFileToProject(
            "src/addons/Demo/Test/Entity/Base.php",
            "<?php\n\nnamespace Demo\\Test\\Entity;\n\nclass Base\n{\n\tprotected function assertItemExists(\$id, \$with = null, \$phraseKey = null) {}\n\tprotected function assertItemTitle(\$id, \$title) {}\n}\n",
        )
        assertPhrase("\$this->assertItemExists(\$id, null, 'demo_ti<caret>tle');")
        myFixture.enableInspections(XfUnknownPhrasePhpInspection())
        configurePhp("\$this->assertItemExists(\$id, 'Profile', 'missing_item'); \$this->assertItemTitle(\$id, 'Title');")
        val warnings = myFixture.doHighlighting().filter { it.description?.contains("is not found") == true }
        assertEquals(listOf("missing_item"), warnings.map { it.text })
    }

    fun testOnlyPhrasesAreChecked() {
        myFixture.enableInspections(XfUnknownPhrasePhpInspection())
        configurePhp(
            "\$structure->columns = ['a' => ['type' => self::STR, 'required' => 'missing_required', 'default' => 'plain']," +
                " 'b' => ['type' => self::STR, 'match' => ['alphanumeric', 'missing_match']]," +
                " 'c' => ['type' => self::STR, 'match' => 'alphanumeric', 'required' => true, 'unique' => 'demo_title']];\n" +
                "\$this->filter(['required' => 'bool', 'unique' => 'str', 'type' => 'str', 'match' => ['type', 'str']]);\n" +
                "\$this->assertRecordExists('XF:User', \$id, 'Profile', 'missing_record');\n" +
                "\$this->assertRecordExistsByUnique('XF:User', \$id, 'username', 'Profile');\n" +
                "\$this->assertRecordExists('XF:User', \$id, phraseKey: 'demo_title', with: 'Profile');",
        )
        val warnings = myFixture.doHighlighting().filter { it.description?.contains("is not found") == true }
        assertEquals(listOf("missing_required", "missing_match", "missing_record"), warnings.sortedBy { it.startOffset }.map { it.text })
    }

    fun testCompletionInColumnOption() {
        configurePhp("\$structure->columns = ['title' => ['type' => self::STR, 'required' => 'demo_<caret>']];")
        val variants = myFixture.completeBasic()?.map { it.lookupString }
        if (variants == null) assertTrue(myFixture.editor.document.text.contains("'demo_title'")) else assertContainsElements(variants, "demo_title")
    }

    private fun assertPhrase(statement: String) {
        configurePhp(statement)
        val found = myFixture.file.findReferenceAt(myFixture.caretOffset)
        val references = if (found is PsiMultiReference) found.references.toList() else listOfNotNull(found)
        val reference = references.filterIsInstance<XfPhpNameReference>().singleOrNull()
        assertNotNull(statement, reference)
        assertEquals(statement, "demo_title.txt", (reference!!.multiResolve(false).firstOrNull()?.element as? PsiFile)?.name)
    }

    private fun configurePhp(statement: String) {
        val caret = statement.indexOf("<caret>")
        val prefix = "<?php\n\nnamespace Demo\\Test\\Entity;\n\nclass Demo extends Base\n{\n\tpublic function demo(\$structure, \$id)\n\t{\n\t\t"
        files++
        val file = myFixture.addFileToProject("src/addons/Demo/Test/Entity/Demo$files.php", prefix + statement.replace("<caret>", "") + "\n\t}\n}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        if (caret >= 0) myFixture.editor.caretModel.moveToOffset(prefix.length + caret)
    }
}
