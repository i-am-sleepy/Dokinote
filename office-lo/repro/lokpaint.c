#define LOK_USE_UNSTABLE_API
#include <LibreOfficeKit/LibreOfficeKit.h>
#include <LibreOfficeKit/LibreOfficeKitInit.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
int main(int argc, char** argv) {
    const char* prog = getenv("LOK_PROGRAM_DIR"); if (!prog) prog = "/usr/lib/libreoffice/program";
    LibreOfficeKit* p = lok_init(prog);
    if (!p) { printf("lok_init failed\n"); return 1; }
    LibreOfficeKitDocument* d = p->pClass->documentLoad(p, argv[1]);
    if (!d) { printf("load failed: %s\n", p->pClass->getError(p)); return 2; }
    d->pClass->initializeForRendering(d, NULL);
    long w = 0, h = 0;
    d->pClass->getDocumentSize(d, &w, &h);
    printf("size %ld x %ld parts %d\n", w, h, d->pClass->getParts(d));
    char* rects = d->pClass->getPartPageRectangles(d);
    printf("pages: %s\n", rects ? rects : "(null)");
    int page = atoi(argv[2]);
    long x0 = 0, y0 = 0, pw = w, ph = 0;
    if (rects) {
        char* s = strdup(rects); char* sp; int i = 0;
        for (char* t = strtok_r(s, ";", &sp); t; t = strtok_r(NULL, ";", &sp), i++) {
            if (i == page) { sscanf(t, "%ld, %ld, %ld, %ld", &x0, &y0, &pw, &ph); }
        }
    }
    printf("page %d rect: %ld %ld %ld %ld\n", page, x0, y0, pw, ph);
    int pxw = 720; int pxh = (int)((double)pxw * ph / pw);
    unsigned char* buf = calloc((size_t)pxw * pxh * 4, 1);
    d->pClass->paintTile(d, buf, pxw, pxh, (int)x0, (int)y0, (int)pw, (int)ph);
    FILE* f = fopen(argv[3], "wb"); fprintf(f, "%d %d\n", pxw, pxh); fwrite(buf, 1, (size_t)pxw * pxh * 4, f); fclose(f);
    fflush(stdout); _exit(0); /* skip the engine shutdown (it aborts on desktop) */
    d->pClass->destroy(d);
    p->pClass->destroy(p);
    return 0;
}
