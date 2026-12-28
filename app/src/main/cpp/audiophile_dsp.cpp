/** audiophile_dsp — Pure C++17 64-bit Parametric EQ, BS2B Crossfeed, Stereo Tools, and Soft-Limiter. */

// ═══ Includes ═══
#include "audiophile_dsp.h"

#include "audio_dsp_pipeline.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace {

// ═══ Constants ═══
constexpr double PI = 3.14159265358979323846;
constexpr double MIN_BIQUAD_FREQ_HZ = 10.0;
constexpr double MAX_NYQUIST_FRACTION = 0.47;
constexpr double MIN_PEQ_GAIN_DB = -18.0;
constexpr double MAX_PEQ_GAIN_DB = 18.0;
constexpr double MIN_PEQ_Q = 0.10;
constexpr double MAX_PEQ_Q = 18.0;
constexpr double MIN_PREAMP_DB = -24.0;
constexpr double MAX_PREAMP_DB = 12.0;
constexpr double MIN_CROSSFEED_HZ = 500.0;
constexpr double MAX_CROSSFEED_HZ = 1200.0;
constexpr double MIN_CROSSFEED_FEED_DB = 1.0;
constexpr double MAX_CROSSFEED_FEED_DB = 15.0;
constexpr double MIN_BALANCE_DB = -12.0;
constexpr double MAX_BALANCE_DB = 12.0;

constexpr double MIN_COMP_ATTACK_MS = 0.5;
constexpr double MAX_COMP_ATTACK_MS = 200.0;
constexpr double MIN_COMP_RELEASE_MS = 10.0;
constexpr double MAX_COMP_RELEASE_MS = 2000.0;
constexpr double MIN_COMP_RATIO = 1.0;
constexpr double MAX_COMP_RATIO = 20.0;
constexpr double MIN_COMP_FREQ_HZ = 20.0;
constexpr double MAX_COMP_FREQ_HZ = 20000.0;
constexpr double COMP_LPF_BYPASS_HZ = 19995.0;
constexpr double MIN_COMP_THRESHOLD_DB = -60.0;
constexpr double MAX_COMP_THRESHOLD_DB = 0.0;
constexpr double MIN_COMP_GAIN_DB = 0.0;
constexpr double MAX_COMP_GAIN_DB = 24.0;
constexpr double COMP_DETECTOR_FLOOR = 1e-12;

constexpr double SURROUND_REFL_LPF_HZ = 8200.0;
constexpr double SURROUND_SIDE_AIR_HZ = 6500.0;

constexpr double FLAT_DB_EPSILON = 0.01;
constexpr double GAIN_RAMP_MS = 12.0;
constexpr double DENORMAL_FLUSH_THRESHOLD = 1e-24;

constexpr double SOFT_LIMITER_KNEE = 0.9440608762859234;
constexpr double SOFT_LIMITER_CEILING = 0.9999;

// ═══ Private Math Helpers ═══
double sanitizeFinite(double v, double lo, double hi, double fallback) noexcept {
    return std::isfinite(v) ? std::clamp(v, lo, hi) : fallback;
}

double dbToLinear(double db) noexcept {
    return std::pow(10.0, db / 20.0);
}

double flushDenormal(double v) noexcept {
    return (std::isfinite(v) && std::fabs(v) >= DENORMAL_FLUSH_THRESHOLD) ? v : 0.0;
}

bool bandHasEffect(const PeqBandConfig& band) noexcept {
    if (!band.enabled || band.type == PeqFilterType::BYPASS) return false;
    switch (band.type) {
        case PeqFilterType::PEAKING:
        case PeqFilterType::LOW_SHELF:
        case PeqFilterType::HIGH_SHELF:
            return std::fabs(static_cast<double>(band.gainDb)) >= FLAT_DB_EPSILON;
        case PeqFilterType::LOW_PASS:
        case PeqFilterType::HIGH_PASS:
        case PeqFilterType::BAND_PASS:
            return true;
        case PeqFilterType::BYPASS:
            return false;
    }
    return false;
}

bool floatEq(float a, float b) noexcept {
    return std::fabs(a - b) < 1e-6f;
}

double applySoftLimiterSample(double sample) noexcept {
    const double absVal = std::fabs(sample);
    if (absVal <= SOFT_LIMITER_KNEE) {
        return sample;
    }
    constexpr double headroom = SOFT_LIMITER_CEILING - SOFT_LIMITER_KNEE;
    const double limited = SOFT_LIMITER_KNEE +
        headroom * std::tanh((absVal - SOFT_LIMITER_KNEE) / headroom);
    return (sample < 0.0) ? -limited : limited;
}

uint32_t nextSplitMix32(uint64_t& state) noexcept {
    state ^= state >> 12;
    state ^= state << 25;
    state ^= state >> 27;
    return static_cast<uint32_t>((state * 0x2545F4914F6CDD1DULL) >> 32);
}

}

// ═══ UserDspConfig Contract Predicates ═══
bool UserDspConfig::hasPeqActive() const noexcept {
    if (!masterEnabled || !peqEnabled) return false;
    if (std::fabs(static_cast<double>(preampDb)) >= FLAT_DB_EPSILON) return true;
    return std::any_of(bands.begin(), bands.end(), bandHasEffect);
}

bool UserDspConfig::hasCrossfeedActive(int channels) const noexcept {
    return masterEnabled && crossfeedEnabled && (outputDeviceCode != DSP_OUTPUT_SPEAKER) && (channels == 2);
}

bool UserDspConfig::hasStereoToolsActive() const noexcept {
    if (!masterEnabled) return false;
    return (std::fabs(static_cast<double>(balanceDb)) >= FLAT_DB_EPSILON) ||
           monoFoldDown ||
           swapChannels ||
           invertPhase;
}

bool UserDspConfig::hasCompressorActive() const noexcept {
    return masterEnabled && compressorEnabled && (outputDeviceCode != DSP_OUTPUT_SPEAKER);
}

bool UserDspConfig::hasSurroundActive(int channels) const noexcept {
    return masterEnabled && surroundEnabled && (outputDeviceCode != DSP_OUTPUT_SPEAKER) && (channels == 2);
}

bool UserDspConfig::hasActiveProcessing(int channels) const noexcept {
    if (!masterEnabled) return false;
    return hasPeqActive() ||
           hasCrossfeedActive(channels) ||
           hasStereoToolsActive() ||
           hasCompressorActive() ||
           hasSurroundActive(channels);
}

uint32_t UserDspConfig::activeStageFlags(int channels) const noexcept {
    if (!hasActiveProcessing(channels)) return DSP_STAGE_NONE;
    uint32_t flags = DSP_STAGE_NONE;
    if (hasPeqActive()) flags |= DSP_STAGE_PEQ;
    if (hasCrossfeedActive(channels)) flags |= DSP_STAGE_CROSSFEED;
    if (hasStereoToolsActive()) flags |= DSP_STAGE_STEREO_TOOLS;
    if (hasCompressorActive()) flags |= DSP_STAGE_COMPRESSOR;
    if (hasSurroundActive(channels)) flags |= DSP_STAGE_SURROUND;
    if (limiterEnabled) flags |= DSP_STAGE_LIMITER;
    return flags;
}

bool UserDspConfig::equalsParams(const UserDspConfig& other) const noexcept {
    if (masterEnabled != other.masterEnabled ||
        peqEnabled != other.peqEnabled ||
        !floatEq(preampDb, other.preampDb) ||
        crossfeedEnabled != other.crossfeedEnabled ||
        !floatEq(crossfeedCutoffHz, other.crossfeedCutoffHz) ||
        !floatEq(crossfeedFeedDb, other.crossfeedFeedDb) ||
        !floatEq(balanceDb, other.balanceDb) ||
        monoFoldDown != other.monoFoldDown ||
        swapChannels != other.swapChannels ||
        invertPhase != other.invertPhase ||
        limiterEnabled != other.limiterEnabled ||
        compressorEnabled != other.compressorEnabled ||
        !floatEq(compressorAttackMs, other.compressorAttackMs) ||
        !floatEq(compressorReleaseMs, other.compressorReleaseMs) ||
        !floatEq(compressorRatio, other.compressorRatio) ||
        !floatEq(compressorFreqHz, other.compressorFreqHz) ||
        !floatEq(compressorThresholdDb, other.compressorThresholdDb) ||
        !floatEq(compressorGainDb, other.compressorGainDb) ||
        outputDeviceCode != other.outputDeviceCode ||
        !floatEq(mediaVolumeNormalized, other.mediaVolumeNormalized) ||
        surroundEnabled != other.surroundEnabled ||
        surroundPreset != other.surroundPreset ||
        !floatEq(surroundWidth, other.surroundWidth)) {
        return false;
    }
    for (size_t i = 0; i < AUDIOPHILE_MAX_PEQ_BANDS; ++i) {
        const auto& a = bands[i];
        const auto& b = other.bands[i];
        if (a.enabled != b.enabled ||
            a.type != b.type ||
            !floatEq(a.freqHz, b.freqHz) ||
            !floatEq(a.gainDb, b.gainDb) ||
            !floatEq(a.q, b.q)) {
            return false;
        }
    }
    return true;
}

// ═══ AudiophileDspEngine Implementation ═══
void AudiophileDspEngine::configure(int sampleRate, int channels, const UserDspConfig& config) noexcept {
    const int safeRate = std::max(8000, sampleRate);
    const int safeCh = std::clamp(channels, 1, AUDIOPHILE_MAX_CHANNELS);
    const bool geometryChanged = (safeRate != sampleRate_) || (safeCh != channels_);
    const bool coldStart = !configured_ || geometryChanged;

    sampleRate_ = safeRate;
    channels_ = safeCh;
    configured_ = true;
    config_ = config;

    if (coldStart) {
        resetState();
    }
    recomputeCoefficients(coldStart);
}

void AudiophileDspEngine::updateConfigLive(const UserDspConfig& config) noexcept {
    const bool wasActive = active_;
    config_ = config;
    recomputeCoefficients(!wasActive);
    if (!active_ && wasActive) {
        resetState();
    }
}

void AudiophileDspEngine::resetState(bool unconfigure) noexcept {
    if (unconfigure) {
        configured_ = false;
    }
    for (auto& bandRows : biquadState_) {
        for (auto& chState : bandRows) {
            chState = BiquadChannelState{};
        }
    }
    for (auto& cs : bs2bState_) {
        cs = Bs2bChannelState{};
    }
    compSidechainState_.fill(0.0);
    compGainDbSmoothed_ = 0.0;
    surroundSideHpfState_ = BiquadChannelState{};
    surroundSideAirShelfState_ = BiquadChannelState{};
    resetSpatialState();
    halDitherState_ = 0x9E3779B97F4A7C15ULL;
    currentPreampLinear_ = targetPreampLinear_;
    currentLeftGain_ = targetLeftGain_;
    currentRightGain_ = targetRightGain_;
    compCurrentMakeupLinear_ = compressorActive_ ? compTargetMakeupLinear_ : 1.0;
    surroundCurrentWidth_ = surroundActive_ ? surroundTargetWidth_ : 0.0;
}

void AudiophileDspEngine::resetSpatialState() noexcept {
    earlyReflBuf_.fill(0.0);
    earlyReflWritePos_ = 0u;
    surroundReflLpfL_ = 0.0;
    surroundReflLpfR_ = 0.0;
}

double AudiophileDspEngine::nextTpdfDither() noexcept {
    constexpr double inv2Pow32 = 1.0 / 4294967296.0;
    const double u1 = static_cast<double>(nextSplitMix32(halDitherState_)) * inv2Pow32;
    const double u2 = static_cast<double>(nextSplitMix32(halDitherState_)) * inv2Pow32;
    return u1 - u2;
}

void AudiophileDspEngine::recomputeCoefficients(bool resetSlewToTarget) noexcept {
    activeFlags_ = config_.activeStageFlags(channels_);
    active_ = (activeFlags_ != DSP_STAGE_NONE);
    if (!active_) {
        targetPreampLinear_ = 1.0;
        targetLeftGain_ = 1.0;
        targetRightGain_ = 1.0;
        if (resetSlewToTarget) {
            currentPreampLinear_ = 1.0;
            currentLeftGain_ = 1.0;
            currentRightGain_ = 1.0;
        }
        stereoToolsActive_ = false;
        limiterActive_ = false;
        compressorActive_ = false;
        surroundActive_ = false;
        surroundTargetWidth_ = 0.0;
        surroundCurrentWidth_ = 0.0;
        surroundSideHpfState_ = BiquadChannelState{};
        surroundSideAirShelf_ = BiquadCoeffs{};
        surroundSideAirShelfState_ = BiquadChannelState{};
        earlyReflEnabled_ = false;
        compTargetMakeupLinear_ = 1.0;
        compCurrentMakeupLinear_ = 1.0;
        compSidechainLpfActive_ = false;
        compSidechainState_.fill(0.0);
        compGainDbSmoothed_ = 0.0;
        bs2b_ = Bs2bCoeffs{};
        for (auto& bq : biquads_) {
            bq = BiquadCoeffs{};
        }
        return;
    }

    const double fs = static_cast<double>(std::max(8000, sampleRate_));
    const double maxFreq = fs * MAX_NYQUIST_FRACTION;

    // ─── 1. Preamp & 10-Band RBJ Biquad Cascade ───
    const bool peqStage = (activeFlags_ & DSP_STAGE_PEQ) != 0u;
    if (peqStage) {
        const double preampClamped = sanitizeFinite(static_cast<double>(config_.preampDb), MIN_PREAMP_DB, MAX_PREAMP_DB, 0.0);
        targetPreampLinear_ = dbToLinear(preampClamped);

        for (size_t i = 0; i < AUDIOPHILE_MAX_PEQ_BANDS; ++i) {
            const auto& band = config_.bands[i];
            auto& dst = biquads_[i];
            if (!bandHasEffect(band)) {
                dst = BiquadCoeffs{};
                biquadState_[i].fill(BiquadChannelState{});
                continue;
            }

            const double fc = sanitizeFinite(static_cast<double>(band.freqHz), MIN_BIQUAD_FREQ_HZ, maxFreq, 1000.0);
            const double q = sanitizeFinite(static_cast<double>(band.q), MIN_PEQ_Q, MAX_PEQ_Q, 1.41);
            const double gainDb = sanitizeFinite(static_cast<double>(band.gainDb), MIN_PEQ_GAIN_DB, MAX_PEQ_GAIN_DB, 0.0);

            const double w0 = 2.0 * PI * fc / fs;
            const double cosW0 = std::cos(w0);
            const double sinW0 = std::sin(w0);
            const double alpha = sinW0 / (2.0 * q);
            const double A = std::pow(10.0, gainDb / 40.0);

            double b0 = 1.0;
            double b1 = 0.0;
            double b2 = 0.0;
            double a0 = 1.0;
            double a1 = 0.0;
            double a2 = 0.0;

            switch (band.type) {
                case PeqFilterType::PEAKING:
                    b0 = 1.0 + alpha * A;
                    b1 = -2.0 * cosW0;
                    b2 = 1.0 - alpha * A;
                    a0 = 1.0 + alpha / A;
                    a1 = -2.0 * cosW0;
                    a2 = 1.0 - alpha / A;
                    break;
                case PeqFilterType::LOW_SHELF: {
                    const double sqrtA2 = 2.0 * std::sqrt(A) * alpha;
                    b0 = A * ((A + 1.0) - (A - 1.0) * cosW0 + sqrtA2);
                    b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cosW0);
                    b2 = A * ((A + 1.0) - (A - 1.0) * cosW0 - sqrtA2);
                    a0 = (A + 1.0) + (A - 1.0) * cosW0 + sqrtA2;
                    a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cosW0);
                    a2 = (A + 1.0) + (A - 1.0) * cosW0 - sqrtA2;
                    break;
                }
                case PeqFilterType::HIGH_SHELF: {
                    const double sqrtA2 = 2.0 * std::sqrt(A) * alpha;
                    b0 = A * ((A + 1.0) + (A - 1.0) * cosW0 + sqrtA2);
                    b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0);
                    b2 = A * ((A + 1.0) + (A - 1.0) * cosW0 - sqrtA2);
                    a0 = (A + 1.0) - (A - 1.0) * cosW0 + sqrtA2;
                    a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW0);
                    a2 = (A + 1.0) - (A - 1.0) * cosW0 - sqrtA2;
                    break;
                }
                case PeqFilterType::LOW_PASS:
                    b0 = 0.5 * (1.0 - cosW0);
                    b1 = 1.0 - cosW0;
                    b2 = b0;
                    a0 = 1.0 + alpha;
                    a1 = -2.0 * cosW0;
                    a2 = 1.0 - alpha;
                    break;
                case PeqFilterType::HIGH_PASS:
                    b0 = 0.5 * (1.0 + cosW0);
                    b1 = -(1.0 + cosW0);
                    b2 = b0;
                    a0 = 1.0 + alpha;
                    a1 = -2.0 * cosW0;
                    a2 = 1.0 - alpha;
                    break;
                case PeqFilterType::BAND_PASS:
                    b0 = alpha;
                    b1 = 0.0;
                    b2 = -alpha;
                    a0 = 1.0 + alpha;
                    a1 = -2.0 * cosW0;
                    a2 = 1.0 - alpha;
                    break;
                case PeqFilterType::BYPASS:
                    break;
            }

            if (std::fabs(a0) < 1e-18) {
                dst = BiquadCoeffs{};
                continue;
            }
            const double invA0 = 1.0 / a0;
            dst.active = true;
            dst.b0 = b0 * invA0;
            dst.b1 = b1 * invA0;
            dst.b2 = b2 * invA0;
            dst.a1 = a1 * invA0;
            dst.a2 = a2 * invA0;
        }
    } else {
        targetPreampLinear_ = 1.0;
        for (auto& bq : biquads_) {
            bq = BiquadCoeffs{};
        }
        for (auto& bandRows : biquadState_) {
            bandRows.fill(BiquadChannelState{});
        }
    }

    // ─── 2. Complementary Bilinear BS2B Crossfeed (Stereo Only) ───
    if ((activeFlags_ & DSP_STAGE_CROSSFEED) != 0u && channels_ == 2) {
        const double fCut = sanitizeFinite(static_cast<double>(config_.crossfeedCutoffHz), MIN_CROSSFEED_HZ, MAX_CROSSFEED_HZ, 700.0);
        const double feedDb = sanitizeFinite(static_cast<double>(config_.crossfeedFeedDb), MIN_CROSSFEED_FEED_DB, MAX_CROSSFEED_FEED_DB, 4.5);

        const double k = dbToLinear(feedDb);
        const double gCross = 1.0 / (1.0 + k);
        const double gDirect = 1.0 - gCross;

        const double x = std::tan(PI * std::min(fCut, maxFreq) / fs);
        const double invDenom = 1.0 / (1.0 + x);

        bs2b_.active = true;
        bs2b_.a1 = (x - 1.0) * invDenom;
        bs2b_.b0Cross = gCross * x * invDenom;
        bs2b_.b1Cross = bs2b_.b0Cross;
        bs2b_.b0Direct = (1.0 + gDirect * x) * invDenom;
        bs2b_.b1Direct = (gDirect * x - 1.0) * invDenom;
    } else {
        bs2b_ = Bs2bCoeffs{};
        bs2bState_.fill(Bs2bChannelState{});
    }

    // ─── 3. Stereo Tools & Channel Balance ───
    stereoToolsActive_ = (activeFlags_ & DSP_STAGE_STEREO_TOOLS) != 0u;
    const double balDb = sanitizeFinite(static_cast<double>(config_.balanceDb), MIN_BALANCE_DB, MAX_BALANCE_DB, 0.0);
    if (stereoToolsActive_ && std::fabs(balDb) >= FLAT_DB_EPSILON) {
        targetLeftGain_ = (balDb > 0.0) ? dbToLinear(-balDb) : 1.0;
        targetRightGain_ = (balDb < 0.0) ? dbToLinear(balDb) : 1.0;
    } else {
        targetLeftGain_ = 1.0;
        targetRightGain_ = 1.0;
    }
    if (stereoToolsActive_ && config_.invertPhase) {
        targetLeftGain_ = -targetLeftGain_;
        targetRightGain_ = -targetRightGain_;
    }

    limiterActive_ = (activeFlags_ & DSP_STAGE_LIMITER) != 0u;

    // ─── 4. 64-bit Sidechain-LPF Peak Compressor ───
    const bool wasCompressorActive = compressorActive_;
    compressorActive_ = (activeFlags_ & DSP_STAGE_COMPRESSOR) != 0u;
    if (compressorActive_) {
        const double attackMs = sanitizeFinite(static_cast<double>(config_.compressorAttackMs), MIN_COMP_ATTACK_MS, MAX_COMP_ATTACK_MS, 10.0);
        const double releaseMs = sanitizeFinite(static_cast<double>(config_.compressorReleaseMs), MIN_COMP_RELEASE_MS, MAX_COMP_RELEASE_MS, 120.0);
        const double ratio = sanitizeFinite(static_cast<double>(config_.compressorRatio), MIN_COMP_RATIO, MAX_COMP_RATIO, 2.0);
        const double freqHz = sanitizeFinite(static_cast<double>(config_.compressorFreqHz), MIN_COMP_FREQ_HZ, MAX_COMP_FREQ_HZ, 20000.0);
        const double threshDb = sanitizeFinite(static_cast<double>(config_.compressorThresholdDb), MIN_COMP_THRESHOLD_DB, MAX_COMP_THRESHOLD_DB, -18.0);
        const double gainDb = sanitizeFinite(static_cast<double>(config_.compressorGainDb), MIN_COMP_GAIN_DB, MAX_COMP_GAIN_DB, 0.0);

        compAttackCoeff_ = std::exp(-1.0 / std::max(1.0, 0.001 * attackMs * fs));
        compReleaseCoeff_ = std::exp(-1.0 / std::max(1.0, 0.001 * releaseMs * fs));
        compRatio_ = ratio;
        compThresholdDb_ = threshDb;
        compTargetMakeupLinear_ = dbToLinear(gainDb);

        if (freqHz < COMP_LPF_BYPASS_HZ) {
            const double safeFc = std::min(freqHz, maxFreq);
            compSidechainLpfActive_ = true;
            compSidechainLpfAlpha_ = 1.0 - std::exp(-2.0 * PI * safeFc / fs);
        } else {
            compSidechainLpfActive_ = false;
            compSidechainLpfAlpha_ = 1.0;
            compSidechainState_.fill(0.0);
        }

        if (!wasCompressorActive) {
            compSidechainState_.fill(0.0);
            compGainDbSmoothed_ = 0.0;
            compCurrentMakeupLinear_ = 1.0;
        }
    } else {
        compTargetMakeupLinear_ = 1.0;
        compCurrentMakeupLinear_ = 1.0;
        compSidechainLpfActive_ = false;
        compSidechainState_.fill(0.0);
        compGainDbSmoothed_ = 0.0;
    }

    if (resetSlewToTarget) {
        currentPreampLinear_ = targetPreampLinear_;
        currentLeftGain_ = targetLeftGain_;
        currentRightGain_ = targetRightGain_;
    }

    // ─── Shared Biquad Coefficient Helper (Surround Virtualizer) ───
    auto computeSimpleBiquad = [fs, maxFreq](PeqFilterType type, double freqHz, double q, double gainDb) noexcept -> BiquadCoeffs {
        const double fc = std::clamp(freqHz, MIN_BIQUAD_FREQ_HZ, maxFreq);
        const double safeQ = std::clamp(q, MIN_PEQ_Q, MAX_PEQ_Q);
        const double w0 = 2.0 * PI * fc / fs;
        const double cosW0 = std::cos(w0);
        const double sinW0 = std::sin(w0);
        const double alpha = sinW0 / (2.0 * safeQ);
        const double A = std::pow(10.0, gainDb / 40.0);
        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a0 = 1.0, a1 = 0.0, a2 = 0.0;
        if (type == PeqFilterType::HIGH_PASS) {
            b0 = 0.5 * (1.0 + cosW0);
            b1 = -(1.0 + cosW0);
            b2 = b0;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cosW0;
            a2 = 1.0 - alpha;
        } else if (type == PeqFilterType::LOW_PASS) {
            b0 = 0.5 * (1.0 - cosW0);
            b1 = 1.0 - cosW0;
            b2 = b0;
            a0 = 1.0 + alpha;
            a1 = -2.0 * cosW0;
            a2 = 1.0 - alpha;
        } else if (type == PeqFilterType::HIGH_SHELF) {
            const double sqrtA2 = 2.0 * std::sqrt(A) * alpha;
            b0 = A * ((A + 1.0) + (A - 1.0) * cosW0 + sqrtA2);
            b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0);
            b2 = A * ((A + 1.0) + (A - 1.0) * cosW0 - sqrtA2);
            a0 = (A + 1.0) - (A - 1.0) * cosW0 + sqrtA2;
            a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW0);
            a2 = (A + 1.0) - (A - 1.0) * cosW0 - sqrtA2;
        } else {
            b0 = 1.0 + alpha * A;
            b1 = -2.0 * cosW0;
            b2 = 1.0 - alpha * A;
            a0 = 1.0 + alpha / A;
            a1 = -2.0 * cosW0;
            a2 = 1.0 - alpha / A;
        }
        BiquadCoeffs out{};
        if (std::fabs(a0) < 1e-18) return out;
        const double invA0 = 1.0 / a0;
        out.active = true;
        out.b0 = b0 * invA0;
        out.b1 = b1 * invA0;
        out.b2 = b2 * invA0;
        out.a1 = a1 * invA0;
        out.a2 = a2 * invA0;
        return out;
    };

    // ─── 6. Surround Virtualizer (Bluetooth / Wired / USB DAC Only) ───
    const bool wasSurroundActive = surroundActive_;
    surroundActive_ = (activeFlags_ & DSP_STAGE_SURROUND) != 0u;
    if (surroundActive_) {
        const double width = sanitizeFinite(static_cast<double>(config_.surroundWidth), 0.0, 1.0, 0.55);
        surroundTargetWidth_ = width;
        if (!wasSurroundActive || resetSlewToTarget) {
            surroundCurrentWidth_ = resetSlewToTarget ? width : 0.0;
            surroundSideHpfState_ = BiquadChannelState{};
            surroundSideAirShelfState_ = BiquadChannelState{};
            resetSpatialState();
        }

        double sideHpfHz = 165.0;
        double reflBase = 0.18;
        double airGainDb = 2.0;
        double tapL0 = 0.0067, tapL1 = 0.0119, tapL2 = 0.0168;
        double tapR0 = 0.0089, tapR1 = 0.0137, tapR2 = 0.0187;
        if (config_.surroundPreset == SURROUND_PRESET_NATURAL) {
            sideHpfHz = 155.0;
            surroundBaseWidth_ = 1.0;
            surroundMaxExtraWidth_ = 0.38;
            reflBase = 0.13;
            airGainDb = 1.2;
            tapL0 = 0.0053; tapL1 = 0.0097; tapL2 = 0.0141;
            tapR0 = 0.0069; tapR1 = 0.0113; tapR2 = 0.0164;
        } else if (config_.surroundPreset == SURROUND_PRESET_CINEMA) {
            sideHpfHz = 180.0;
            surroundBaseWidth_ = 1.0;
            surroundMaxExtraWidth_ = 0.72;
            reflBase = 0.24;
            airGainDb = 2.8;
            tapL0 = 0.0079; tapL1 = 0.0133; tapL2 = 0.0181;
            tapR0 = 0.0107; tapR1 = 0.0158; tapR2 = 0.0196;
        } else {
            sideHpfHz = 165.0;
            surroundBaseWidth_ = 1.0;
            surroundMaxExtraWidth_ = 0.55;
            reflBase = 0.18;
            airGainDb = 2.0;
            tapL0 = 0.0067; tapL1 = 0.0119; tapL2 = 0.0168;
            tapR0 = 0.0089; tapR1 = 0.0137; tapR2 = 0.0187;
        }

        surroundSideHpf_ = computeSimpleBiquad(PeqFilterType::HIGH_PASS, sideHpfHz, 0.707, 0.0);
        surroundSideAirShelf_ = (airGainDb * width >= FLAT_DB_EPSILON)
            ? computeSimpleBiquad(PeqFilterType::HIGH_SHELF, SURROUND_SIDE_AIR_HZ, 0.707, airGainDb * width)
            : BiquadCoeffs{};
        const bool canRefl = (sampleRate_ <= EARLY_REFL_MAX_SAMPLE_RATE) && (channels_ == 2);
        earlyReflEnabled_ = canRefl;
        if (canRefl) {
            earlyReflTapsL_[0] = std::clamp<size_t>(static_cast<size_t>(tapL0 * fs), 1u, EARLY_REFL_BUFFER_FRAMES - 1u);
            earlyReflTapsL_[1] = std::clamp<size_t>(static_cast<size_t>(tapL1 * fs), 1u, EARLY_REFL_BUFFER_FRAMES - 1u);
            earlyReflTapsL_[2] = std::clamp<size_t>(static_cast<size_t>(tapL2 * fs), 1u, EARLY_REFL_BUFFER_FRAMES - 1u);
            earlyReflTapsR_[0] = std::clamp<size_t>(static_cast<size_t>(tapR0 * fs), 1u, EARLY_REFL_BUFFER_FRAMES - 1u);
            earlyReflTapsR_[1] = std::clamp<size_t>(static_cast<size_t>(tapR1 * fs), 1u, EARLY_REFL_BUFFER_FRAMES - 1u);
            earlyReflTapsR_[2] = std::clamp<size_t>(static_cast<size_t>(tapR2 * fs), 1u, EARLY_REFL_BUFFER_FRAMES - 1u);
            earlyReflGains_[0] = reflBase;
            earlyReflGains_[1] = reflBase * 0.74;
            earlyReflGains_[2] = reflBase * 0.52;
            surroundReflLpfAlpha_ = 1.0 - std::exp(-2.0 * PI * std::min(SURROUND_REFL_LPF_HZ, maxFreq) / fs);
        }
    } else {
        surroundTargetWidth_ = 0.0;
        surroundCurrentWidth_ = 0.0;
        surroundSideHpfState_ = BiquadChannelState{};
        surroundSideAirShelf_ = BiquadCoeffs{};
        surroundSideAirShelfState_ = BiquadChannelState{};
        earlyReflEnabled_ = false;
    }
}

void AudiophileDspEngine::processPreVolumeInPlace(double* interleaved, size_t frames) noexcept {
    if (!active_ || !interleaved || frames == 0u || channels_ <= 0) return;

    const auto ch = static_cast<size_t>(channels_);
    const double rampFrames = std::max(1.0, static_cast<double>(sampleRate_) * (GAIN_RAMP_MS / 1000.0));
    const double maxPreampStep = std::max(1e-6, std::fabs(targetPreampLinear_ - currentPreampLinear_) / rampFrames);
    const double maxBalStep = 2.0 / rampFrames;

    // ─── Stage 1: Smooth Preamp Gain ───
    const bool preampActive =
        (std::fabs(targetPreampLinear_ - 1.0) > 1e-6) ||
        (std::fabs(currentPreampLinear_ - 1.0) > 1e-6);
    if (preampActive) {
        double pGain = currentPreampLinear_;
        const bool ramping = std::fabs(targetPreampLinear_ - pGain) > 1e-12;
        if (!ramping) {
            const size_t totalSamples = frames * ch;
            for (size_t i = 0; i < totalSamples; ++i) {
                interleaved[i] *= pGain;
            }
        } else {
            for (size_t f = 0; f < frames; ++f) {
                const double diff = targetPreampLinear_ - pGain;
                pGain = (std::fabs(diff) <= maxPreampStep)
                    ? targetPreampLinear_
                    : (pGain + ((diff > 0.0) ? maxPreampStep : -maxPreampStep));
                double* const row = interleaved + f * ch;
                for (size_t c = 0; c < ch; ++c) {
                    row[c] *= pGain;
                }
            }
        }
        currentPreampLinear_ = std::isfinite(pGain) ? pGain : 0.0;
    }

    // ─── Stage 2: 10-Band 64-bit Biquad Cascade ───
    for (size_t b = 0; b < AUDIOPHILE_MAX_PEQ_BANDS; ++b) {
        const auto& bq = biquads_[b];
        if (!bq.active) continue;

        if (ch == 2u) {
            double z1L = biquadState_[b][0].z1;
            double z2L = biquadState_[b][0].z2;
            double z1R = biquadState_[b][1].z1;
            double z2R = biquadState_[b][1].z2;

            const double b0 = bq.b0;
            const double b1 = bq.b1;
            const double b2 = bq.b2;
            const double a1 = bq.a1;
            const double a2 = bq.a2;

            for (size_t f = 0; f < frames; ++f) {
                const size_t idx = f * 2u;
                const double xL = interleaved[idx];
                const double yL = b0 * xL + z1L;
                z1L = b1 * xL - a1 * yL + z2L;
                z2L = b2 * xL - a2 * yL;
                interleaved[idx] = yL;

                const double xR = interleaved[idx + 1u];
                const double yR = b0 * xR + z1R;
                z1R = b1 * xR - a1 * yR + z2R;
                z2R = b2 * xR - a2 * yR;
                interleaved[idx + 1u] = yR;
            }

            biquadState_[b][0].z1 = flushDenormal(z1L);
            biquadState_[b][0].z2 = flushDenormal(z2L);
            biquadState_[b][1].z1 = flushDenormal(z1R);
            biquadState_[b][1].z2 = flushDenormal(z2R);
        } else {
            for (size_t c = 0; c < ch; ++c) {
                double z1 = biquadState_[b][c].z1;
                double z2 = biquadState_[b][c].z2;
                const double b0 = bq.b0;
                const double b1 = bq.b1;
                const double b2 = bq.b2;
                const double a1 = bq.a1;
                const double a2 = bq.a2;

                for (size_t f = 0; f < frames; ++f) {
                    const size_t idx = f * ch + c;
                    const double x = interleaved[idx];
                    const double y = b0 * x + z1;
                    z1 = b1 * x - a1 * y + z2;
                    z2 = b2 * x - a2 * y;
                    interleaved[idx] = y;
                }

                biquadState_[b][c].z1 = flushDenormal(z1);
                biquadState_[b][c].z2 = flushDenormal(z2);
            }
        }
    }

    // ─── Stage 3: BS2B Headphone Crossfeed (Stereo) ───
    if (bs2b_.active && ch == 2u) {
        double zdL = bs2bState_[0].zDirect;
        double zcL = bs2bState_[0].zCross;
        double zdR = bs2bState_[1].zDirect;
        double zcR = bs2bState_[1].zCross;

        const double b0d = bs2b_.b0Direct;
        const double b1d = bs2b_.b1Direct;
        const double b0c = bs2b_.b0Cross;
        const double b1c = bs2b_.b1Cross;
        const double a1 = bs2b_.a1;

        for (size_t f = 0; f < frames; ++f) {
            const size_t idx = f * 2u;
            const double inL = interleaved[idx];
            const double inR = interleaved[idx + 1u];

            const double dirL = b0d * inL + zdL;
            zdL = b1d * inL - a1 * dirL;
            const double crossL = b0c * inR + zcL;
            zcL = b1c * inR - a1 * crossL;

            const double dirR = b0d * inR + zdR;
            zdR = b1d * inR - a1 * dirR;
            const double crossR = b0c * inL + zcR;
            zcR = b1c * inL - a1 * crossR;

            interleaved[idx] = dirL + crossL;
            interleaved[idx + 1u] = dirR + crossR;
        }

        bs2bState_[0].zDirect = flushDenormal(zdL);
        bs2bState_[0].zCross = flushDenormal(zcL);
        bs2bState_[1].zDirect = flushDenormal(zdR);
        bs2bState_[1].zCross = flushDenormal(zcR);
    }

    // ─── Stage 4: Stereo Tools (Swap, Mono Fold-Down, Balance, Polarity) ───
    if (stereoToolsActive_ ||
        std::fabs(currentLeftGain_ - 1.0) > 1e-6 ||
        std::fabs(currentRightGain_ - 1.0) > 1e-6) {
        double lGain = currentLeftGain_;
        double rGain = currentRightGain_;
        const bool doSwap = config_.swapChannels && (ch == 2u);
        const bool doMono = config_.monoFoldDown && (ch == 2u);
        const bool ramping =
            (std::fabs(targetLeftGain_ - lGain) > 1e-12) ||
            (std::fabs(targetRightGain_ - rGain) > 1e-12);

        if (ch == 2u) {
            for (size_t f = 0; f < frames; ++f) {
                if (ramping) {
                    const double diffL = targetLeftGain_ - lGain;
                    lGain = (std::fabs(diffL) <= maxBalStep)
                        ? targetLeftGain_
                        : (lGain + ((diffL > 0.0) ? maxBalStep : -maxBalStep));
                    const double diffR = targetRightGain_ - rGain;
                    rGain = (std::fabs(diffR) <= maxBalStep)
                        ? targetRightGain_
                        : (rGain + ((diffR > 0.0) ? maxBalStep : -maxBalStep));
                }
                const size_t idx = f * 2u;
                double l = interleaved[idx];
                double r = interleaved[idx + 1u];
                if (doSwap) std::swap(l, r);
                if (doMono) {
                    const double m = 0.5 * (l + r);
                    l = m;
                    r = m;
                }
                interleaved[idx] = l * lGain;
                interleaved[idx + 1u] = r * rGain;
            }
        } else {
            for (size_t f = 0; f < frames; ++f) {
                if (ramping) {
                    const double diffL = targetLeftGain_ - lGain;
                    lGain = (std::fabs(diffL) <= maxBalStep)
                        ? targetLeftGain_
                        : (lGain + ((diffL > 0.0) ? maxBalStep : -maxBalStep));
                }
                double* const row = interleaved + f * ch;
                for (size_t c = 0; c < ch; ++c) {
                    row[c] *= lGain;
                }
            }
        }
        currentLeftGain_ = std::isfinite(lGain) ? lGain : 0.0;
        currentRightGain_ = std::isfinite(rGain) ? rGain : 0.0;
    }

    // ─── Stage 6: Surround Virtualizer (Bluetooth / Wired / USB DAC Only) ───
    if (surroundActive_) {
        processSurroundInPlace(interleaved, frames);
    }

    // ─── Stage 7: 64-bit Sidechain-LPF Peak Compressor + Safety Soft-Limiter ───
    if (compressorActive_) {
        const double slope = 1.0 - (1.0 / compRatio_);
        const double attackCoeff = compAttackCoeff_;
        const double releaseCoeff = compReleaseCoeff_;
        const double threshDb = compThresholdDb_;
        const double targetMakeup = compTargetMakeupLinear_;
        double makeup = compCurrentMakeupLinear_;
        const double maxMakeupStep = std::max(1e-6, std::fabs(targetMakeup - makeup) / rampFrames);
        const bool lpfActive = compSidechainLpfActive_;
        const double lpfAlpha = compSidechainLpfAlpha_;
        double grDb = compGainDbSmoothed_;

        for (size_t f = 0; f < frames; ++f) {
            double* const row = interleaved + f * ch;
            double peak = 0.0;
            for (size_t c = 0; c < ch; ++c) {
                double det = row[c];
                if (!std::isfinite(det)) det = 0.0;
                if (lpfActive) {
                    const double s = compSidechainState_[c] + lpfAlpha * (det - compSidechainState_[c]);
                    const double safeS = std::isfinite(s) ? s : 0.0;
                    compSidechainState_[c] = safeS;
                    det = safeS;
                }
                const double absDet = std::fabs(det);
                if (absDet > peak) peak = absDet;
            }

            const double levelDb = 20.0 * std::log10(std::max(peak, COMP_DETECTOR_FLOOR));
            const double targetGrDb = (levelDb > threshDb && slope > 0.0)
                ? (threshDb - levelDb) * slope
                : 0.0;
            const double coeff = (targetGrDb < grDb) ? attackCoeff : releaseCoeff;
            grDb = coeff * grDb + (1.0 - coeff) * targetGrDb;

            const double diffMakeup = targetMakeup - makeup;
            makeup = (std::fabs(diffMakeup) <= maxMakeupStep)
                ? targetMakeup
                : (makeup + ((diffMakeup > 0.0) ? maxMakeupStep : -maxMakeupStep));

            const double totalGain = dbToLinear(grDb) * makeup;
            for (size_t c = 0; c < ch; ++c) {
                const double out = row[c] * totalGain;
                row[c] = std::isfinite(out) ? applySoftLimiterSample(out) : 0.0;
            }
        }

        if (lpfActive) {
            for (size_t c = 0; c < ch; ++c) {
                compSidechainState_[c] = flushDenormal(compSidechainState_[c]);
            }
        }
        compGainDbSmoothed_ = flushDenormal(grDb);
        compCurrentMakeupLinear_ = makeup;
    }
}

void AudiophileDspEngine::processSurroundInPlace(double* interleaved, size_t frames) noexcept {
    if (!surroundActive_ || !interleaved || frames == 0u || channels_ != 2) return;
    const double rampFrames = std::max(1.0, static_cast<double>(sampleRate_) * (GAIN_RAMP_MS / 1000.0));
    const double maxWidthStep = std::max(1e-6, 1.0 / rampFrames);
    double curW = surroundCurrentWidth_;
    const double tgtW = surroundTargetWidth_;
    const bool doRefl = earlyReflEnabled_;
    const auto& sBq = surroundSideHpf_;
    const auto& airBq = surroundSideAirShelf_;
    double z1 = surroundSideHpfState_.z1;
    double z2 = surroundSideHpfState_.z2;
    double airZ1 = surroundSideAirShelfState_.z1;
    double airZ2 = surroundSideAirShelfState_.z2;

    for (size_t f = 0; f < frames; ++f) {
        const double diff = tgtW - curW;
        curW = (std::fabs(diff) <= maxWidthStep)
            ? tgtW
            : (curW + ((diff > 0.0) ? maxWidthStep : -maxWidthStep));

        const size_t idx = f * 2u;
        const double inL = std::isfinite(interleaved[idx]) ? interleaved[idx] : 0.0;
        const double inR = std::isfinite(interleaved[idx + 1u]) ? interleaved[idx + 1u] : 0.0;

        const double m = 0.5 * (inL + inR);
        const double rawS = 0.5 * (inL - inR);
        const double hpS = sBq.active ? (sBq.b0 * rawS + z1) : rawS;
        if (sBq.active) {
            z1 = sBq.b1 * rawS - sBq.a1 * hpS + z2;
            z2 = sBq.b2 * rawS - sBq.a2 * hpS;
        }
        const double airyS = airBq.active ? (airBq.b0 * hpS + airZ1) : hpS;
        if (airBq.active) {
            airZ1 = airBq.b1 * hpS - airBq.a1 * airyS + airZ2;
            airZ2 = airBq.b2 * hpS - airBq.a2 * airyS;
        }
        const double width = surroundBaseWidth_ + surroundMaxExtraWidth_ * curW;
        const double lowSide = rawS - hpS;
        double outL = m + lowSide + airyS * width;
        double outR = m - lowSide - airyS * width;

        if (doRefl) {
            const size_t w = earlyReflWritePos_;
            const size_t rL0 = (w + EARLY_REFL_BUFFER_FRAMES - earlyReflTapsL_[0]) % EARLY_REFL_BUFFER_FRAMES;
            const size_t rL1 = (w + EARLY_REFL_BUFFER_FRAMES - earlyReflTapsL_[1]) % EARLY_REFL_BUFFER_FRAMES;
            const size_t rL2 = (w + EARLY_REFL_BUFFER_FRAMES - earlyReflTapsL_[2]) % EARLY_REFL_BUFFER_FRAMES;
            const size_t rR0 = (w + EARLY_REFL_BUFFER_FRAMES - earlyReflTapsR_[0]) % EARLY_REFL_BUFFER_FRAMES;
            const size_t rR1 = (w + EARLY_REFL_BUFFER_FRAMES - earlyReflTapsR_[1]) % EARLY_REFL_BUFFER_FRAMES;
            const size_t rR2 = (w + EARLY_REFL_BUFFER_FRAMES - earlyReflTapsR_[2]) % EARLY_REFL_BUFFER_FRAMES;
            const double refL = earlyReflBuf_[rL0 * 2u + 1u] * earlyReflGains_[0] -
                                earlyReflBuf_[rL1 * 2u] * earlyReflGains_[1] +
                                earlyReflBuf_[rL2 * 2u + 1u] * earlyReflGains_[2];
            const double refR = -earlyReflBuf_[rR0 * 2u] * earlyReflGains_[0] +
                                earlyReflBuf_[rR1 * 2u + 1u] * earlyReflGains_[1] -
                                earlyReflBuf_[rR2 * 2u] * earlyReflGains_[2];
            surroundReflLpfL_ += surroundReflLpfAlpha_ * (refL - surroundReflLpfL_);
            surroundReflLpfR_ += surroundReflLpfAlpha_ * (refR - surroundReflLpfR_);
            if (!std::isfinite(surroundReflLpfL_)) surroundReflLpfL_ = 0.0;
            if (!std::isfinite(surroundReflLpfR_)) surroundReflLpfR_ = 0.0;
            const double sendL = (m * 0.25) + airyS;
            const double sendR = (m * 0.25) - airyS;
            earlyReflBuf_[w * 2u] = std::isfinite(sendL) ? sendL : 0.0;
            earlyReflBuf_[w * 2u + 1u] = std::isfinite(sendR) ? sendR : 0.0;
            earlyReflWritePos_ = (w + 1u) % EARLY_REFL_BUFFER_FRAMES;
            outL += surroundReflLpfL_ * curW;
            outR += surroundReflLpfR_ * curW;
        }

        const double comp = 1.0 / (1.0 + 0.14 * curW);
        outL *= comp;
        outR *= comp;
        interleaved[idx] = std::isfinite(outL) ? outL : 0.0;
        interleaved[idx + 1u] = std::isfinite(outR) ? outR : 0.0;
    }

    surroundSideHpfState_.z1 = flushDenormal(z1);
    surroundSideHpfState_.z2 = flushDenormal(z2);
    surroundSideAirShelfState_.z1 = flushDenormal(airZ1);
    surroundSideAirShelfState_.z2 = flushDenormal(airZ2);
    surroundReflLpfL_ = flushDenormal(surroundReflLpfL_);
    surroundReflLpfR_ = flushDenormal(surroundReflLpfR_);
    surroundCurrentWidth_ = curW;
}

void AudiophileDspEngine::processLimiterInPlace(double* interleaved, size_t frames) const noexcept {
    if (!active_ || !limiterActive_ || !interleaved || frames == 0u || channels_ <= 0) return;
    const size_t totalSamples = frames * static_cast<size_t>(channels_);
    for (size_t i = 0; i < totalSamples; ++i) {
        const double s = interleaved[i];
        if (!std::isfinite(s)) {
            interleaved[i] = 0.0;
            continue;
        }
        interleaved[i] = applySoftLimiterSample(s);
    }
}

size_t AudiophileDspEngine::processHalPcm(
    const uint8_t* src,
    uint8_t* dst,
    size_t frames,
    int pcmEncoding,
    bool ditherEnabled
) noexcept {
    if (!src || !dst || frames == 0u || channels_ <= 0) return 0u;

    const auto enc = static_cast<AudioInputEncoding>(pcmEncoding);
    const size_t sampleBytes = static_cast<size_t>(AudioDspPipeline::inputBytesPerSampleOrBlock(enc));
    const auto ch = static_cast<size_t>(channels_);
    const size_t frameBytes = sampleBytes * ch;
    size_t offsetFrames = 0u;

    while (offsetFrames < frames) {
        const size_t batchFrames = std::min(frames - offsetFrames, HAL_BLOCK_FRAMES);
        const size_t batchSamples = batchFrames * ch;
        const uint8_t* srcPtr = src + offsetFrames * frameBytes;
        uint8_t* dstPtr = dst + offsetFrames * frameBytes;

        switch (enc) {
            case AudioInputEncoding::PCM_16BIT: {
                constexpr double inv16 = 1.0 / 32768.0;
                for (size_t i = 0; i < batchSamples; ++i) {
                    const auto v = static_cast<int16_t>(
                        static_cast<uint16_t>(srcPtr[i * 2u]) |
                        (static_cast<uint16_t>(srcPtr[i * 2u + 1u]) << 8)
                    );
                    halWorkBuf_[i] = static_cast<double>(v) * inv16;
                }
                break;
            }
            case AudioInputEncoding::PCM_24BIT: {
                constexpr double inv24 = 1.0 / 2147483648.0;
                for (size_t i = 0; i < batchSamples; ++i) {
                    const uint8_t* p = srcPtr + i * 3u;
                    const uint32_t raw = (static_cast<uint32_t>(p[0]) << 8) |
                                         (static_cast<uint32_t>(p[1]) << 16) |
                                         (static_cast<uint32_t>(p[2]) << 24);
                    halWorkBuf_[i] = static_cast<double>(static_cast<int32_t>(raw)) * inv24;
                }
                break;
            }
            case AudioInputEncoding::PCM_32BIT: {
                constexpr double inv32 = 1.0 / 2147483648.0;
                for (size_t i = 0; i < batchSamples; ++i) {
                    int32_t v = 0;
                    std::memcpy(&v, srcPtr + i * 4u, sizeof(int32_t));
                    halWorkBuf_[i] = static_cast<double>(v) * inv32;
                }
                break;
            }
            case AudioInputEncoding::PCM_FLOAT: {
                for (size_t i = 0; i < batchSamples; ++i) {
                    float f = 0.0f;
                    std::memcpy(&f, srcPtr + i * 4u, sizeof(float));
                    halWorkBuf_[i] = std::isfinite(f) ? static_cast<double>(f) : 0.0;
                }
                break;
            }
            default:
                return 0u;
        }

        processPreVolumeInPlace(halWorkBuf_.data(), batchFrames);
        processLimiterInPlace(halWorkBuf_.data(), batchFrames);

        switch (enc) {
            case AudioInputEncoding::PCM_16BIT: {
                for (size_t i = 0; i < batchSamples; ++i) {
                    const double s = std::isfinite(halWorkBuf_[i]) ? std::clamp(halWorkBuf_[i], -1.0, 1.0) : 0.0;
                    double scaled = s * 32768.0;
                    if (ditherEnabled) scaled += nextTpdfDither();
                    const int32_t s16 = std::clamp<int32_t>(static_cast<int32_t>(std::llround(scaled)), -32768, 32767);
                    dstPtr[i * 2u] = static_cast<uint8_t>(s16 & 0xFF);
                    dstPtr[i * 2u + 1u] = static_cast<uint8_t>((s16 >> 8) & 0xFF);
                }
                break;
            }
            case AudioInputEncoding::PCM_24BIT: {
                for (size_t i = 0; i < batchSamples; ++i) {
                    const double s = std::isfinite(halWorkBuf_[i]) ? std::clamp(halWorkBuf_[i], -1.0, 1.0) : 0.0;
                    double scaled = s * 8388608.0;
                    if (ditherEnabled) scaled += nextTpdfDither();
                    const int32_t s24 = std::clamp<int32_t>(static_cast<int32_t>(std::llround(scaled)), -8388608, 8388607);
                    const auto u = static_cast<uint32_t>(s24);
                    dstPtr[i * 3u] = static_cast<uint8_t>(u & 0xFFu);
                    dstPtr[i * 3u + 1u] = static_cast<uint8_t>((u >> 8) & 0xFFu);
                    dstPtr[i * 3u + 2u] = static_cast<uint8_t>((u >> 16) & 0xFFu);
                }
                break;
            }
            case AudioInputEncoding::PCM_32BIT: {
                for (size_t i = 0; i < batchSamples; ++i) {
                    const double s = std::isfinite(halWorkBuf_[i]) ? std::clamp(halWorkBuf_[i], -1.0, 1.0) : 0.0;
                    const int64_t rounded = static_cast<int64_t>(std::llround(s * 2147483648.0));
                    const auto s32 = static_cast<int32_t>(std::clamp<int64_t>(rounded, -2147483648LL, 2147483647LL));
                    std::memcpy(dstPtr + i * 4u, &s32, sizeof(int32_t));
                }
                break;
            }
            case AudioInputEncoding::PCM_FLOAT: {
                for (size_t i = 0; i < batchSamples; ++i) {
                    const double s = std::isfinite(halWorkBuf_[i]) ? halWorkBuf_[i] : 0.0;
                    const float f = static_cast<float>(s);
                    std::memcpy(dstPtr + i * 4u, &f, sizeof(float));
                }
                break;
            }
            default:
                break;
        }

        offsetFrames += batchFrames;
    }

    return frames * frameBytes;
}
