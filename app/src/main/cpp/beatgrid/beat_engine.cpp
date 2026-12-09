// Beat-grid engine: original implementation, no third-party code.
//
// Pipeline: log-band spectral flux onsets -> autocorrelation tempo candidates (log-Gaussian prior)
// -> dynamic-programming beat tracker (Ellis-style, own implementation) -> sub-frame refinement on a
// 1 ms attack envelope -> least-squares tempo fit -> downbeat phase -> phrase markers.
// Loudness follows ITU-R BS.1770 (K-weighting, 400 ms blocks, absolute and relative gating).
#include "beat_engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>

namespace plug {
namespace {

constexpr int kBandCount = 40;
constexpr double kMinBpm = 55.0;
constexpr double kMaxBpm = 210.0;
constexpr double kMinAnalysisSeconds = 8.0;
constexpr double kDpTightness = 400.0;
constexpr double kSilenceMeanSquare = 1e-6;  // about -60 dBFS
constexpr double kFrameLatencyMs = 0.0;       // calibrated by the on-device self test

double sq(double v) { return v * v; }

double median(std::vector<double> v) {
    if (v.empty()) return 0.0;
    const size_t mid = v.size() / 2;
    std::nth_element(v.begin(), v.begin() + mid, v.end());
    return v[mid];
}

// Half-wave rectified difference from the local mean, scaled to unit RMS.
std::vector<float> normalizeOnsets(const std::vector<float> &raw, double fps) {
    const int n = static_cast<int>(raw.size());
    const int w = std::max(3, static_cast<int>(fps * 0.4));
    std::vector<double> prefix(n + 1, 0.0);
    for (int i = 0; i < n; ++i) prefix[i + 1] = prefix[i] + raw[i];
    std::vector<float> out(n, 0.f);
    double energy = 0.0;
    for (int i = 0; i < n; ++i) {
        const int lo = std::max(0, i - w);
        const int hi = std::min(n, i + w + 1);
        const double mean = (prefix[hi] - prefix[lo]) / (hi - lo);
        const double v = std::max(0.0, raw[i] - mean);
        out[i] = static_cast<float>(v);
        energy += v * v;
    }
    const double rms = std::sqrt(energy / std::max(1, n));
    if (rms < 1e-9) return std::vector<float>(n, 0.f);
    for (float &v : out) v = static_cast<float>(v / rms);
    return out;
}

}  // namespace

BeatEngine::BeatEngine(int sampleRate)
    : sr_(sampleRate),
      fftSize_(sampleRate >= 32000 ? 2048 : 1024),
      hop_(fftSize_ / 4),
      fps_(static_cast<double>(sampleRate) / (fftSize_ / 4)),
      fft_(sampleRate >= 32000 ? 2048 : 1024),
      fineBin_(std::max(1, sampleRate / 1000)),
      fineMsPerBin_(1000.0 * std::max(1, sampleRate / 1000) / sampleRate),
      subBlock_(std::max(1, sampleRate / 10)) {
    window_.resize(fftSize_);
    for (int i = 0; i < fftSize_; ++i) {
        window_[i] = static_cast<float>(0.5 - 0.5 * std::cos(2.0 * M_PI * i / fftSize_));
    }
    buf_.assign(fftSize_, 0.f);
    re_.assign(fftSize_, 0.f);
    im_.assign(fftSize_, 0.f);

    const double fLo = 40.0;
    const double fHi = std::min(10000.0, 0.45 * sr_);
    const int maxBin = fftSize_ / 2;
    int prevHi = 1;
    for (int b = 0; b < kBandCount; ++b) {
        const double f0 = fLo * std::pow(fHi / fLo, static_cast<double>(b) / kBandCount);
        const double f1 = fLo * std::pow(fHi / fLo, static_cast<double>(b + 1) / kBandCount);
        int lo = std::max(prevHi, static_cast<int>(std::lround(f0 * fftSize_ / sr_)));
        lo = std::min(lo, maxBin - 1);
        int hi = std::max(lo + 1, static_cast<int>(std::lround(f1 * fftSize_ / sr_)));
        hi = std::min(hi, maxBin);
        bandLo_.push_back(lo);
        bandHi_.push_back(hi);
        prevHi = hi;
        if (f1 <= 200.0) ++lowBandCount_;
    }
    lowBandCount_ = std::max(1, lowBandCount_);
    prevBand_.assign(kBandCount, 0.f);
    setupKWeighting();
}

void BeatEngine::setupKWeighting() {
    // High shelf then high pass (RBJ forms with the BS.1770 parameters).
    {
        const double g = 3.999843853973347, q = 0.7071752369554196, f0 = 1681.9744509555319;
        const double a = std::pow(10.0, g / 40.0);
        const double w0 = 2.0 * M_PI * f0 / sr_;
        const double cw = std::cos(w0);
        const double alpha = std::sin(w0) / (2.0 * q);
        const double sa = 2.0 * std::sqrt(a) * alpha;
        const double a0 = (a + 1) - (a - 1) * cw + sa;
        shelf_.b0 = a * ((a + 1) + (a - 1) * cw + sa) / a0;
        shelf_.b1 = -2.0 * a * ((a - 1) + (a + 1) * cw) / a0;
        shelf_.b2 = a * ((a + 1) + (a - 1) * cw - sa) / a0;
        shelf_.a1 = 2.0 * ((a - 1) - (a + 1) * cw) / a0;
        shelf_.a2 = ((a + 1) - (a - 1) * cw - sa) / a0;
    }
    {
        const double q = 0.5003270373253953, f0 = 38.13547087613982;
        const double w0 = 2.0 * M_PI * f0 / sr_;
        const double cw = std::cos(w0);
        const double alpha = std::sin(w0) / (2.0 * q);
        const double a0 = 1.0 + alpha;
        highpass_.b0 = (1.0 + cw) / 2.0 / a0;
        highpass_.b1 = -(1.0 + cw) / a0;
        highpass_.b2 = (1.0 + cw) / 2.0 / a0;
        highpass_.a1 = -2.0 * cw / a0;
        highpass_.a2 = (1.0 - alpha) / a0;
    }
}

void BeatEngine::feed(const float *samples, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        double x = samples[i];
        if (!std::isfinite(x)) x = 0.0;
        if (x > 4.0) x = 4.0;
        if (x < -4.0) x = -4.0;

        const double y = highpass_.process(shelf_.process(x));
        subSum_ += y * y;
        if (++subCount_ == subBlock_) {
            subMeanSquare_.push_back(subSum_ / subBlock_);
            subSum_ = 0.0;
            subCount_ = 0;
        }

        fineAcc_ += static_cast<float>(std::fabs(x));
        if (++fineCount_ == fineBin_) {
            fine_.push_back(fineAcc_ / fineBin_);
            fineAcc_ = 0.f;
            fineCount_ = 0;
        }

        buf_[fill_++] = static_cast<float>(x);
        if (fill_ == fftSize_) {
            processFrame();
            std::memmove(buf_.data(), buf_.data() + hop_, sizeof(float) * (fftSize_ - hop_));
            fill_ = fftSize_ - hop_;
        }
        ++samplesSeen_;
    }
}

void BeatEngine::processFrame() {
    for (int i = 0; i < fftSize_; ++i) {
        re_[i] = buf_[i] * window_[i];
        im_[i] = 0.f;
    }
    fft_.forward(re_.data(), im_.data());

    const float norm = 4.0f / static_cast<float>(fftSize_);
    float flux = 0.f, lowFlux = 0.f;
    for (int b = 0; b < kBandCount; ++b) {
        float sum = 0.f;
        for (int k = bandLo_[b]; k < bandHi_[b]; ++k) {
            sum += std::sqrt(re_[k] * re_[k] + im_[k] * im_[k]);
        }
        const float mean = sum / static_cast<float>(bandHi_[b] - bandLo_[b]);
        const float level = std::log1p(1000.0f * mean * norm);
        const float rise = level - prevBand_[b];
        prevBand_[b] = level;
        if (rise > 0.f) {
            flux += rise;
            if (b < lowBandCount_) lowFlux += rise;
        }
    }
    float energy = 0.f;
    for (int i = fftSize_ - hop_; i < fftSize_; ++i) energy += buf_[i] * buf_[i];

    if (!primed_) {
        primed_ = true;
        flux = 0.f;
        lowFlux = 0.f;
    }
    onset_.push_back(flux / kBandCount);
    lowOnset_.push_back(lowFlux / lowBandCount_);
    frameEnergy_.push_back(energy / hop_);
}

double BeatEngine::frameTimeMs(double frame) const {
    return (frame * hop_ + fftSize_ * 0.5) * 1000.0 / sr_ + kFrameLatencyMs;
}

void BeatEngine::measureLoudness(BeatGridResult &out) const {
    const size_t subs = subMeanSquare_.size();
    if (subs < 4) return;
    std::vector<double> blocks;
    blocks.reserve(subs);
    for (size_t k = 0; k + 4 <= subs; ++k) {
        blocks.push_back((subMeanSquare_[k] + subMeanSquare_[k + 1] + subMeanSquare_[k + 2] +
                          subMeanSquare_[k + 3]) / 4.0);
    }
    auto loudness = [](double z) { return -0.691 + 10.0 * std::log10(z); };
    double sum = 0.0;
    size_t n = 0;
    for (double z : blocks) {
        if (z > 0.0 && loudness(z) > -70.0) {
            sum += z;
            ++n;
        }
    }
    if (n == 0) return;
    const double relativeGate = loudness(sum / n) - 10.0;
    double gatedSum = 0.0;
    size_t gated = 0;
    for (double z : blocks) {
        if (z > 0.0 && loudness(z) > -70.0 && loudness(z) > relativeGate) {
            gatedSum += z;
            ++gated;
        }
    }
    if (gated == 0) return;
    out.lufs = loudness(gatedSum / gated);
    out.hasLoudness = true;
}

BeatGridResult BeatEngine::finish() {
    BeatGridResult r;
    r.durationMs = static_cast<double>(samplesSeen_) * 1000.0 / sr_;
    measureLoudness(r);

    const int frames = static_cast<int>(onset_.size());
    if (frames < fps_ * kMinAnalysisSeconds) return r;

    const std::vector<float> o = normalizeOnsets(onset_, fps_);
    const std::vector<float> low = normalizeOnsets(lowOnset_, fps_);

    // ---- Tempo candidates from the onset autocorrelation. ----
    const int lagMin = std::max(2, static_cast<int>(std::floor(fps_ * 60.0 / kMaxBpm)));
    const int lagMax = static_cast<int>(std::ceil(fps_ * 60.0 / kMinBpm));
    if (frames < lagMax * 4) return r;
    std::vector<double> acf(lagMax + 2, 0.0);
    for (int lag = 0; lag <= lagMax + 1; ++lag) {
        double s = 0.0;
        for (int i = 0; i + lag < frames; ++i) s += static_cast<double>(o[i]) * o[i + lag];
        acf[lag] = s / (frames - lag);
    }
    if (acf[0] <= 1e-9) return r;

    std::vector<double> score(lagMax + 2, 0.0);
    double meanAcf = 0.0;
    for (int lag = lagMin; lag <= lagMax; ++lag) {
        const double bpm = 60.0 * fps_ / lag;
        score[lag] = acf[lag] * std::exp(-0.5 * sq(std::log2(bpm / 120.0)));
        meanAcf += acf[lag];
    }
    meanAcf /= (lagMax - lagMin + 1);

    std::vector<int> peaks;
    for (int lag = lagMin; lag <= lagMax; ++lag) {
        if (score[lag] > score[lag - 1] && score[lag] >= score[lag + 1] && score[lag] > 0.0) {
            peaks.push_back(lag);
        }
    }
    std::sort(peaks.begin(), peaks.end(), [&](int a, int b) { return score[a] > score[b]; });
    for (int lag : peaks) {
        const double den = acf[lag - 1] - 2.0 * acf[lag] + acf[lag + 1];
        double delta = den < -1e-12 ? 0.5 * (acf[lag - 1] - acf[lag + 1]) / den : 0.0;
        delta = std::max(-0.5, std::min(0.5, delta));
        const double bpm = 60.0 * fps_ / (lag + delta);
        bool distinct = true;
        for (const TempoCandidate &c : r.candidates) {
            if (std::fabs(c.bpm / bpm - 1.0) < 0.06) distinct = false;
        }
        if (!distinct) continue;
        r.candidates.push_back({bpm, acf[lag] / acf[0]});
        if (r.candidates.size() == 4) break;
    }
    if (r.candidates.empty()) return r;
    r.tempoConfidence = std::max(0.0, std::min(1.0, (acf[peaks.front()] / std::max(meanAcf, 1e-12) - 1.0) / 4.0));

    // ---- Dynamic-programming beat tracking at the strongest tempo. ----
    const double tau = fps_ * 60.0 / r.candidates.front().bpm;
    std::vector<double> best(frames, 0.0);
    std::vector<int> prev(frames, -1);
    const int span = static_cast<int>(std::lround(2.0 * tau));
    const int minGap = std::max(1, static_cast<int>(std::lround(tau / 2.0)));
    for (int i = 0; i < frames; ++i) {
        double bestScore = -std::numeric_limits<double>::infinity();
        int bestJ = -1;
        for (int j = std::max(0, i - span); j <= i - minGap; ++j) {
            const double s = best[j] - kDpTightness * sq(std::log(static_cast<double>(i - j) / tau));
            if (s > bestScore) {
                bestScore = s;
                bestJ = j;
            }
        }
        if (bestJ >= 0 && bestScore > 0.0) {
            best[i] = o[i] + bestScore;
            prev[i] = bestJ;
        } else {
            best[i] = o[i];
        }
    }
    int last = frames - 1;
    {
        const int from = std::max(0, frames - static_cast<int>(std::lround(tau)) - 1);
        for (int i = from; i < frames; ++i) {
            if (best[i] > best[last] || i == from) last = i;
        }
    }
    std::vector<int> chain;
    for (int i = last; i >= 0; i = prev[i]) chain.push_back(i);
    std::reverse(chain.begin(), chain.end());

    // Drop beats the grid extrapolated over digital silence at either end.
    size_t begin = 0, end = chain.size();
    while (begin < end && frameEnergy_[chain[begin]] < kSilenceMeanSquare) ++begin;
    while (end > begin && frameEnergy_[chain[end - 1]] < kSilenceMeanSquare) --end;
    if (end - begin < 8) return r;
    chain.assign(chain.begin() + begin, chain.begin() + end);
    const int n = static_cast<int>(chain.size());

    // ---- Refine each beat on the 1 ms attack envelope. ----
    std::vector<float> smooth(fine_.size(), 0.f);
    {
        double run = 0.0;
        for (size_t m = 0; m < fine_.size(); ++m) {
            run += fine_[m];
            if (m >= 4) run -= fine_[m - 4];
            smooth[m] = static_cast<float>(run / 4.0);
        }
    }
    const int radius = static_cast<int>(60.0 / fineMsPerBin_);
    std::vector<double> t(n);
    std::vector<double> rise;
    for (int k = 0; k < n; ++k) {
        const double estimate = frameTimeMs(chain[k]);
        double chosen = estimate;
        const long center = std::lround(estimate / fineMsPerBin_);
        const long lo = std::max<long>(4, center - radius);
        const long hi = std::min<long>(static_cast<long>(smooth.size()) - 1, center + radius);
        if (hi > lo) {
            rise.clear();
            long peakBin = lo;
            double peak = -1.0;
            for (long m = lo; m <= hi; ++m) {
                const double d = static_cast<double>(smooth[m]) - smooth[m - 4];
                rise.push_back(std::fabs(d));
                if (d > peak) {
                    peak = d;
                    peakBin = m;
                }
            }
            if (peak > 3.0 * median(rise) + 1e-5) chosen = peakBin * fineMsPerBin_;
        }
        if (k > 0 && chosen <= t[k - 1]) chosen = t[k - 1] + 1.0;
        t[k] = chosen;
    }

    // ---- Least-squares tempo and grid residual. ----
    double sx = 0, sy = 0, sxx = 0, sxy = 0;
    for (int k = 0; k < n; ++k) {
        sx += k;
        sy += t[k];
        sxx += static_cast<double>(k) * k;
        sxy += k * t[k];
    }
    const double den = n * sxx - sx * sx;
    const double period = (n * sxy - sx * sy) / den;
    const double intercept = (sy - period * sx) / n;
    if (!(period > 60000.0 / (kMaxBpm * 1.05)) || !(period < 60000.0 / (kMinBpm * 0.95))) return r;
    double resid = 0.0;
    for (int k = 0; k < n; ++k) resid += sq(t[k] - (intercept + period * k));
    r.gridResidualMs = std::sqrt(resid / n);
    r.bpm = std::round(60000.0 / period * 100.0) / 100.0;

    // ---- Downbeat phase assuming 4/4: kick-weighted onset strength per bar position. ----
    double phaseScore[4] = {0, 0, 0, 0};
    double meanBeatEnergy = 0.0;
    std::vector<double> beatEnergy(n, 0.0);
    for (int k = 0; k < n; ++k) {
        const int f = chain[k];
        double e = 0.0;
        for (int d = 0; d <= 2; ++d) e = std::max<double>(e, frameEnergy_[std::min(frames - 1, f + d)]);
        beatEnergy[k] = e;
        meanBeatEnergy += e;
    }
    meanBeatEnergy = std::max(meanBeatEnergy / n, 1e-12);
    for (int k = 0; k < n; ++k) {
        const int f = chain[k];
        float a = 0.f, b = 0.f;
        for (int d = -1; d <= 1; ++d) {
            const int g = std::max(0, std::min(frames - 1, f + d));
            a = std::max(a, o[g]);
            b = std::max(b, low[g]);
        }
        phaseScore[k % 4] += a + 1.5 * b + 2.0 * beatEnergy[k] / meanBeatEnergy;
    }
    int phase = 0;
    for (int p = 0; p < 4; ++p) {        if (phaseScore[p] > phaseScore[phase]) phase = p;
    }
    r.downbeatPhase = phase;
    double others = 0.0;
    for (int p = 0; p < 4; ++p) if (p != phase) others += phaseScore[p] / 3.0;
    r.downbeatConfidence = others > 0.0
        ? std::max(0.0, std::min(1.0, (phaseScore[phase] / others - 1.0) * 4.0)) : 0.0;

    r.beatsMs = t;
    r.firstBeatMs = t.front();
    r.firstDownbeatMs = t[phase];
    r.hasRhythm = true;

    // ---- Phrase markers on the downbeat grid from the bar energy profile. ----
    const int bars = (n - phase) / 4;
    r.phraseBeats = (r.bpm >= 118.0 && n >= 256) ? 32 : 16;
    const int barsPerPhrase = r.phraseBeats / 4;
    if (bars >= 2 * barsPerPhrase) {
        auto beatTime = [&](long index) {
            return index < n ? t[index] : t[n - 1] + (index - (n - 1)) * period;
        };
        std::vector<double> barEnergy(bars, 0.0);
        for (int j = 0; j < bars; ++j) {
            const double a = beatTime(phase + 4L * j) * fps_ / 1000.0;
            const double b = beatTime(phase + 4L * j + 4) * fps_ / 1000.0;
            const int fa = std::max(0, std::min(frames - 1, static_cast<int>(a)));
            const int fb = std::max(fa + 1, std::min(frames, static_cast<int>(b)));
            double s = 0.0;
            for (int f = fa; f < fb; ++f) s += frameEnergy_[f];
            barEnergy[j] = s / (fb - fa);
        }
        const double peakEnergy = *std::max_element(barEnergy.begin(), barEnergy.end());
        std::vector<double> body;
        for (double e : barEnergy) if (e >= 0.1 * peakEnergy) body.push_back(e);
        const double threshold = 0.35 * median(body);

        int introBar = barsPerPhrase;
        for (int b = 0; b + 1 < bars; b += barsPerPhrase) {
            if (barEnergy[b] >= threshold && barEnergy[b + 1] >= threshold) {
                introBar = std::max(b, barsPerPhrase);
                break;
            }
        }
        int lastLoud = bars - 1;
        while (lastLoud > 0 && barEnergy[lastLoud] < threshold) --lastLoud;
        int outroBar = ((lastLoud + 1 + barsPerPhrase - 1) / barsPerPhrase) * barsPerPhrase;
        if (outroBar >= bars) outroBar = (bars / barsPerPhrase) * barsPerPhrase - barsPerPhrase;
        if (outroBar <= introBar) outroBar = introBar + barsPerPhrase;
        if (outroBar < bars) {
            r.introEndMs = beatTime(phase + 4L * introBar);
            r.outroStartMs = beatTime(phase + 4L * outroBar);
        }
    }
    return r;
}

}  // namespace plug
