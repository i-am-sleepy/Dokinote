# JVM checks for the document code that has no Android dependencies

`DocxFixups.kt` and `DocxMerge.kt` use only the JDK, so their logic can be compiled and run on a desktop with plain
`kotlinc` (no Gradle, no Android SDK):

    kotlinc ../../office-app/src/main/java/app/dokinote/office/lok/DocxFixups.kt DocxFixupsTest.kt -include-runtime -d t.jar
    java -Xss256k -jar t.jar [some.docx ...]          # synthetic checks, then runs the fixups on the given files
    kotlinc ../../office-app/src/main/java/app/dokinote/office/lok/DocxMerge.kt DocxMergeTest.kt -include-runtime -d m.jar
    java -Xss512k -cp m.jar app.dokinote.office.lok.DocxMergeTestKt
    kotlinc ../../office-app/src/main/java/app/dokinote/office/lok/DocxMerge.kt DocxMergeFormatTest.kt -include-runtime -d f.jar
    java -Xss512k -cp f.jar app.dokinote.office.lok.DocxMergeFormatTestKt   # font size, colour, highlight merging

Both print PASS/FAIL lines. Real-document checks (MRCP.docx and others) need the user's files and stay out of the repo.
