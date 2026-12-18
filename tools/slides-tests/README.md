# JVM checks for the presentation viewer's plain-Kotlin parts (Claude B)

`PptxMeta.kt` and `SlideGeometry.kt` use only the JDK, so they compile with plain `kotlinc` (see tools/jvm-tests/README.md for getting it):

    python3 gen.py                                   # needs python-pptx; writes deck.pptx (14 slides: notes, a hidden slide, 14 transition types)
    S=../../office-app/src/main/java/app/dokinote/office/slides
    kotlinc $S/PptxMeta.kt $S/TransitionGeometry.kt PptxMetaTest.kt -include-runtime -d meta.jar && java -jar meta.jar deck.pptx
    kotlinc $S/SlideGeometry.kt GeometryTest.kt -include-runtime -d geo.jar && java -jar geo.jar

Both print PASS/FAIL lines and `ALL PASS`.

Morph and media (objects as fractions of the slide, matching, embedded movie):

    python3 gen2.py                                  # writes deck2.pptx
    kotlinc $S/PptxMeta.kt $S/MorphPlanner.kt MorphTest.kt -include-runtime -d morph.jar && java -jar morph.jar deck2.pptx
    python3 morph_proto.py                           # contact sheet of the morph compositing steps on synthetic slides (needs PIL, numpy)

Animation engine (`slides/anim/*`, plain Kotlin; JSON in the format LibreOffice exports, see sd/source/ui/unoidl/unomodel.cxx AnimationsExporter):

    A=$S/anim
    kotlinc $A/MiniJson.kt $A/AnimTree.kt $A/AnimExpr.kt $A/AnimPlayer.kt AnimTest.kt -include-runtime -d anim.jar && java -jar anim.jar

Real engine data without a phone (Ubuntu: `apt-get install -t noble-backports libreoffice-impress libreofficekit-dev` gives 26.2, the app's series):

    python3 gen_flyin.py                             # writes fly.pptx (one picture flying in from below)
    g++ engine_probe.cpp -o engine_probe -ldl
    SAL_USE_VCLPLUGIN=svp ./engine_probe fly.pptx    # writes info.json (presentation info with the timeline)
    SAL_USE_VCLPLUGIN=svp ./engine_probe fly.pptx 0  # also prints the slide-show layers of slide 0

`flyin_engine.json` (used by AnimTest) is such output. Object ids are addresses: they differ on every run.

Layer messages from the engine (which rectangle belongs to which animated object; `slides/anim/LayerMessage.kt`):

    kotlinc $A/MiniJson.kt $A/LayerMessage.kt LayerMessageTest.kt -include-runtime -d layer.jar && java -jar layer.jar


Transition shapes and 3-D scenes (`slides/TransitionGeometry.kt`, plain Kotlin; the Android drawing is in `SlideTransitions.kt`). Checks areas / faces and, with an argument, writes a contact sheet of every effect at six moments (orange = old slide, blue = new, white edge = top of a face):

    kotlinc $S/TransitionGeometry.kt TransitionGeometryTest.kt -include-runtime -d tg.jar && java -Djava.awt.headless=true -jar tg.jar sheet.png
