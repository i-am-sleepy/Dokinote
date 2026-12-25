// Runs a desktop LibreOffice (same series as the app's engine) on a deck and writes its presentation info to info.json,
// then prints the slide-show layers of slide argv[2] (and with argv[3] saves each layer picture as <argv[3]>_<n>.raw). See README.md.
#define LOK_USE_UNSTABLE_API 1
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <string>
#include <LibreOfficeKit/LibreOfficeKitInit.h>
#include <LibreOfficeKit/LibreOfficeKit.h>
int main(int argc, char** argv) {
    LibreOfficeKit* office = lok_init_2("/usr/lib/libreoffice/program", "file:///tmp/lokprofile");
    if (!office) { puts("no office"); return 1; }
    LibreOfficeKitDocument* d = office->pClass->documentLoad(office, argv[1]);
    if (!d) { printf("load failed %s\n", office->pClass->getError(office)); return 1; }
    d->pClass->initializeForRendering(d, "");
    char* info = d->pClass->getPresentationInfo(d);
    FILE* f = fopen("info.json", "w"); fputs(info, f); fclose(f);
    // render the layers of slide argv[2]
    if (argc > 2) {
        std::string in(info); std::string key = std::string("\"index\": ") + argv[2] + ","; size_t kp = in.find(key); size_t p = in.rfind("\"hash\"", kp); size_t a = in.find('"', in.find(':', p)) + 1; std::string hs = in.substr(a, in.find('"', a) - a);
        unsigned w = 640, h = 360;
        bool ok = d->pClass->createSlideRenderer(d, hs.c_str(), atoi(argv[2]), &w, &h, true, true);
        printf("begin ok=%d %ux%u\n", ok, w, h);
        std::vector<unsigned char> buf(8 << 20);
        for (int i = 0; ok && i < 40; i++) {
            std::fill(buf.begin(), buf.end(), 0);
            bool bmp = false; double scale = 0; char* json = nullptr;
            bool done = d->pClass->renderNextSlideLayer(d, buf.data(), &bmp, &scale, &json);
            printf("layer %d done=%d bitmap=%d scale=%g %s\n", i, done, bmp, scale, json ? json : "");
            if (!done && bmp && argc > 3) { char nm[64]; snprintf(nm, 64, "%s_%d.raw", argv[3], i); FILE* rf = fopen(nm, "wb"); fwrite(buf.data(), 1, (size_t)w * h * 4, rf); fclose(rf); }
            free(json);
            if (done) break;
        }
        d->pClass->postSlideshowCleanup(d);
    }
    fflush(stdout);
    _Exit(0);
}
