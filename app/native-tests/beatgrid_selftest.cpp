// Host-independent self test: build with the NDK, push to the device, run with adb shell.
//   see app/native-tests/run_on_device.ps1
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <vector>

#include "../src/main/cpp/beatgrid/beat_engine.h"

namespace {

struct Synth {
    int sr = 44100;
    std::vector<float> pcm;
    std::vector<double> beatTimes;
    double firstBeatSec = 1.234;
    double bpm = 128.0;
    int introBeats = 16, mainBeats = 96, outroBeats = 16;
    int accent = 0;
    uint32_t seed = 12345;

    float noise() {
        seed = seed * 1664525u + 1013904223u;
        return (static_cast<int32_t>(seed >> 8) / 8388608.0f) - 1.0f;
    }

    void build() {
        const double period = 60.0 / bpm;
        const int total = introBeats + mainBeats + outroBeats;
        const double length = firstBeatSec + (total + 2) * period;
        pcm.assign(static_cast<size_t>(length * sr), 0.f);
        for (int k = 0; k < total; ++k) {
            const double t = firstBeatSec + k * period;
            beatTimes.push_back(t * 1000.0);
            const bool main = k >= introBeats && k < introBeats + mainBeats;
            const bool strong = k % 4 == accent;
            const double level = main ? (strong ? 0.9 : 0.6) : (strong ? 0.3 : 0.2);
            const size_t start = static_cast<size_t>(t * sr);
            const int len = static_cast<int>(0.2 * sr);
            double phase = 0.0;
            for (int i = 0; i < len && start + i < pcm.size(); ++i) {
                const double x = static_cast<double>(i) / sr;
                const double f = 50.0 + 90.0 * std::exp(-x / 0.03);
                phase += 2.0 * M_PI * f / sr;
                pcm[start + i] += static_cast<float>(level * std::sin(phase) * std::exp(-x / 0.07));
            }
            if (main) {
                const size_t hat = start + static_cast<size_t>(0.5 * period * sr);
                for (int i = 0; i < static_cast<int>(0.02 * sr) && hat + i < pcm.size(); ++i) {
                    pcm[hat + i] += 0.15f * noise() * std::exp(-static_cast<float>(i) / (0.006f * sr));
                }
            }
        }
    }
};

int failures = 0;

void check(bool ok, const char *what, double value) {
    std::printf("  [%s] %s = %.3f\n", ok ? "PASS" : "FAIL", what, value);
    if (!ok) ++failures;
}

void runCase(double bpm, int sr, size_t chunk, int accent = 0) {
    Synth s;
    s.bpm = bpm;
    s.sr = sr;
    s.accent = accent;
    s.build();
    std::printf("case bpm=%.1f sr=%d chunk=%zu accent=%d\n", bpm, sr, chunk, accent);

    plug::BeatEngine engine(sr);
    const auto begin = std::chrono::steady_clock::now();
    for (size_t i = 0; i < s.pcm.size(); i += chunk) {
        engine.feed(s.pcm.data() + i, std::min(chunk, s.pcm.size() - i));
    }
    const plug::BeatGridResult r = engine.finish();
    const double wall = std::chrono::duration<double>(std::chrono::steady_clock::now() - begin).count();
    const double audio = s.pcm.size() / static_cast<double>(sr);

    check(r.hasRhythm, "hasRhythm", r.hasRhythm);
    if (!r.hasRhythm) return;
    std::printf("  bpm=%.2f conf=%.2f phase=%d dconf=%.2f first=%.1f down=%.1f lufs=%.2f resid=%.2fms beats=%zu"
                " intro=%.0f outro=%.0f phrase=%d\n",
                r.bpm, r.tempoConfidence, r.downbeatPhase, r.downbeatConfidence, r.firstBeatMs,
                r.firstDownbeatMs, r.lufs, r.gridResidualMs, r.beatsMs.size(), r.introEndMs, r.outroStartMs,
                r.phraseBeats);
    for (const auto &c : r.candidates) std::printf("    candidate %.2f strength %.3f\n", c.bpm, c.strength);

    check(std::fabs(r.bpm - bpm) < 0.3, "bpm error", std::fabs(r.bpm - bpm));
    const double first = s.beatTimes.front();
    const double period = 60000.0 / bpm;
    const double downbeatTruth = first + accent * period;
    check(std::fabs(r.firstBeatMs - first) < 25.0, "first beat error ms", r.firstBeatMs - first);
    check(std::fabs(r.firstDownbeatMs - downbeatTruth) < 25.0, "first downbeat error ms",
          r.firstDownbeatMs - downbeatTruth);
    check(r.downbeatConfidence > 0.1, "downbeat confidence", r.downbeatConfidence);

    double sumErr = 0.0, maxErr = 0.0;
    size_t matched = 0;
    for (double t : r.beatsMs) {
        double best = 1e9;
        for (double truth : s.beatTimes) best = std::min(best, std::fabs(truth - t));
        sumErr += best;
        maxErr = std::max(maxErr, best);
        if (best < 40.0) ++matched;
    }
    check(matched >= s.beatTimes.size() * 9 / 10, "beats matched within 40ms", static_cast<double>(matched));
    const double meanErr = sumErr / std::max<size_t>(1, r.beatsMs.size());
    check(meanErr < 15.0, "mean beat error ms", meanErr);
    std::printf("  max beat error %.1f ms\n", maxErr);
    check(r.hasLoudness && r.lufs < 0 && r.lufs > -40, "lufs plausible", r.lufs);
    check(audio / wall > 20.0, "realtime factor", audio / wall);

    check(std::fabs(r.introEndMs - (downbeatTruth + 16 * period)) < 4 * period, "intro end error ms",
          r.introEndMs - (downbeatTruth + 16 * period));
    check(std::fabs(r.outroStartMs - (downbeatTruth + 112 * period)) < 4 * period, "outro start error ms",
          r.outroStartMs - (downbeatTruth + 112 * period));
}

}  // namespace

int main() {
    runCase(128.0, 44100, 4096);
    runCase(100.0, 44100, 1000);
    runCase(174.0, 22050, 8192);
    runCase(70.0, 44100, 3000);
    runCase(124.0, 44100, 4096, 2);
    std::printf("%s (%d failures)\n", failures == 0 ? "ALL PASS" : "FAILED", failures);
    return failures == 0 ? 0 : 1;
}
