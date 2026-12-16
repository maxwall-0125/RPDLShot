package io.github.maxwall.rpdlshot;

import android.os.ParcelFileDescriptor;

interface ICapture {
    void destroy() = 16777114;

    // role: 0 = 主屏(1920x1080, 16:9)，1 = 副屏(1280x960, 4:3)
    ParcelFileDescriptor capture(int role) = 1;
}
