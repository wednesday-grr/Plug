// Beat-grid engine: original implementation, no third-party code.
#pragma once

#include <cstddef>
#include <vector>

#include "fft.h"

namespace plug {

struct TempoCandidate {
    double bpm;
    double strength;
};

struct BeatGridResult {
    bool hasRhythm = false;
    double bpm = 0.0;
    double tempoConfidence = 0.0;
    int downbeatPhase = 0;
    double downbeatConfidence = 0.0;
    double firstBeatMs = 0.0;
    double firstDownbeatMs = 0.0;
    double lufs = -70.0;
    bool hasLoudness = false;
    double durationMs = 0.0;
    double introEndMs = -1.0;
    double outroStartMs = -1.0;
    int phraseBeats = 16;
    double gridResidualMs = 0.0;
    std::vector<TempoCandidate> candidates;
    std::vector<double> beatsMs;
};

// Streaming analyzer. Feed mono float PCM in arbitrary chunk sizes, then call finish() once.
// Memory use is a few floats per analysis frame, never the PCM itself.
class BeatEngine {
public:
    explicit BeatEngine(int sampleRate);

    void feed(const float *samples, size_t count);

    BeatGridResult finish();

private:
    struct Biquad {
        double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
        double process(double x) {
            const double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    };

    void processFrame();
    void setupKWeighting();
    void measureLoudness(BeatGridResult &out) const;
    double frameTimeMs(double frame) const;

    int sr_;
    int fftSize_;
    int hop_;
    double fps_;
    long long samplesSeen_ = 0;

    Fft fft_;
    std::vector<float> window_;
    std::vector<float> buf_;
    int fill_ = 0;
    std::vector<float> re_, im_;
    std::vector<int> bandLo_, bandHi_;
    std::vector<float> prevBand_;
    int lowBandCount_ = 0;
    bool primed_ = false;

    std::vector<float> onset_;
    std::vector<float> lowOnset_;
    std::vector<float> frameEnergy_;

    int fineBin_;
    double fineMsPerBin_;
    float fineAcc_ = 0.f;
    int fineCount_ = 0;
    std::vector<float> fine_;

    Biquad shelf_, highpass_;
    int subBlock_;
    int subCount_ = 0;
    double subSum_ = 0.0;
    std::vector<double> subMeanSquare_;
};

}  // namespace plug
