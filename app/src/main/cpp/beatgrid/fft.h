// Beat-grid engine: original implementation, no third-party code.
#pragma once

#include <cmath>
#include <cstdint>
#include <utility>
#include <vector>

namespace plug {

// In-place iterative radix-2 complex FFT. Size must be a power of two.
class Fft {
public:
    explicit Fft(int n) : n_(n), cos_(n / 2), sin_(n / 2), rev_(n) {
        int bits = 0;
        while ((1 << bits) < n) ++bits;
        for (int i = 0; i < n / 2; ++i) {
            const double a = -2.0 * M_PI * i / n;
            cos_[i] = static_cast<float>(std::cos(a));
            sin_[i] = static_cast<float>(std::sin(a));
        }
        for (int i = 0; i < n; ++i) {
            int r = 0;
            for (int b = 0; b < bits; ++b) r |= ((i >> b) & 1) << (bits - 1 - b);
            rev_[i] = r;
        }
    }

    int size() const { return n_; }

    void forward(float *re, float *im) const {
        for (int i = 0; i < n_; ++i) {
            const int j = rev_[i];
            if (j > i) {
                std::swap(re[i], re[j]);
                std::swap(im[i], im[j]);
            }
        }
        for (int len = 2; len <= n_; len <<= 1) {
            const int half = len >> 1;
            const int step = n_ / len;
            for (int i = 0; i < n_; i += len) {
                for (int j = 0; j < half; ++j) {
                    const float wr = cos_[j * step];
                    const float wi = sin_[j * step];
                    const int u = i + j;
                    const int v = u + half;
                    const float tr = re[v] * wr - im[v] * wi;
                    const float ti = re[v] * wi + im[v] * wr;
                    re[v] = re[u] - tr;
                    im[v] = im[u] - ti;
                    re[u] += tr;
                    im[u] += ti;
                }
            }
        }
    }

private:
    int n_;
    std::vector<float> cos_;
    std::vector<float> sin_;
    std::vector<int> rev_;
};

}  // namespace plug
