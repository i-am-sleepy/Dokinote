# JVM checks for the presentation viewer's plain-Kotlin parts (Claude B)

`PptxMeta.kt` and `SlideGeometry.kt` use only the JDK, so they compile with plain `kotlinc` (see tools/jvm-tests/README.md for getting it):

    python3 gen.py                                   # needs python-pptx; writes deck.pptx (7 slides: notes, a hidden slide, 7 transition types)
    S=../../office-app/src/main/java/app/dokinote/office/slides
    kotlinc $S/PptxMeta.kt PptxMetaTest.kt -include-runtime -d meta.jar && java -jar meta.jar deck.pptx
    kotlinc $S/SlideGeometry.kt GeometryTest.kt -include-runtime -d geo.jar && java -jar geo.jar

Both print PASS/FAIL lines and `ALL PASS`.

Morph and media (objects as fractions of the slide, matching, embedded movie):

    python3 gen2.py                                  # writes deck2.pptx
    kotlinc $S/PptxMeta.kt $S/MorphPlanner.kt MorphTest.kt -include-runtime -d morph.jar && java -jar morph.jar deck2.pptx
    python3 morph_proto.py                           # contact sheet of the morph compositing steps on synthetic slides (needs PIL, numpy)
