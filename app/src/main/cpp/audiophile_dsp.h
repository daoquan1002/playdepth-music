/** audiophile_dsp — Pure C++17 64-bit Parametric EQ, BS2B Crossfeed, Stereo Tools, and Soft-Limiter. */
#pragma once

// ═══ Includes ═══
#include <array>
#include <cstddef>
#include <cstdint>

// ═══ ABI-Locked Constants & Contracts (Must Match UsbDacNative.kt) ═══
constexpr int AUDIOPHILE_MAX_PEQ_BANDS = 10;
constexpr int AUDIOPHILE_MAX_CHANNELS = 8;

constexpr int DSP_OUTPUT_SPEAKER = 0;
constexpr int DSP_OUTPUT_WIRED_HEADPHONES = 1;
constexpr int DSP_OUTPUT_BLUETOOTH = 2;
constexpr int DSP_OUTPUT_USB_DAC = 3;

constexpr int SURROUND_PRESET_NATURAL = 0;
constexpr int SURROUND_PRESET_MUSIC = 1;
constexpr int SURROUND_PRESET_CINEMA = 2;

constexpr int EARLY_REFL_MAX_SAMPLE_RATE = 192000;
constexpr size_t EARLY_REFL_BUFFER_FRAMES = 3840u;

enum class PeqFilterType : int {
    BYPASS = 0,
    PEAKING = 1,
    LOW_SHELF = 2,
    HIGH_SHELF = 3,
    LOW_PASS = 4,
    HIGH_PASS = 5,
    BAND_PASS = 6
};

struct PeqBandConfig {
    bool enabled = false;
    PeqFilterType type = PeqFilterType::PEAKING;
    float freqHz = 1000.0f;
    float gainDb = 0.0f;
    float q = 1.41f;
};

struct UserDspConfig {
    bool masterEnabled = false;
    bool peqEnabled = false;
    float preampDb = 0.0f;
    std::array<PeqBandConfig, AUDIOPHILE_MAX_PEQ_BANDS> bands{};

    bool crossfeedEnabled = false;
    float crossfeedCutoffHz = 700.0f;
    float crossfeedFeedDb = 4.5f;

    float balanceDb = 0.0f;
    bool monoFoldDown = false;
    bool swapChannels = false;
    bool invertPhase = false;

    bool limiterEnabled = true;

    bool compressorEnabled = false;
    float compressorAttackMs = 10.0f;
    float compressorReleaseMs = 120.0f;
    float compressorRatio = 2.0f;
    float compressorFreqHz = 20000.0f;
    float compressorThresholdDb = -18.0f;
    float compressorGainDb = 0.0f;

    int outputDeviceCode = DSP_OUTPUT_SPEAKER;

    float mediaVolumeNormalized = 1.0f;

    bool surroundEnabled = false;
    int surroundPreset = SURROUND_PRESET_MUSIC;
    float surroundWidth = 0.55f;

    [[nodiscard]] bool hasPeqActive() const noexcept;
    [[nodiscard]] bool hasCrossfeedActive(int channels = 2) const noexcept;
    [[nodiscard]] bool hasStereoToolsActive() const noexcept;
    [[nodiscard]] bool hasCompressorActive() const noexcept;
    [[nodiscard]] bool hasSurroundActive(int channels = 2) const noexcept;
    [[nodiscard]] bool hasActiveProcessing(int channels = 2) const noexcept;
    [[nodiscard]] uint32_t activeStageFlags(int channels = 2) const noexcept;
    [[nodiscard]] bool equalsParams(const UserDspConfig& other) const noexcept;
};

// ═══ 64-bit Audiophile DSP Engine ═══
class AudiophileDspEngine {
public:
    AudiophileDspEngine() = default;

    /**
     * Configures stream geometry (`sampleRate`, `channels`) and initial user DSP state.
     * Clears filter delay lines only when `sampleRate` or `channels` changes.
     */
    void configure(int sampleRate, int channels, const UserDspConfig& config) noexcept;

    /**
     * Updates filter coefficients and gains live without resetting filter delay lines so
     * interactive slider drags never glitch or drop audio frames.
     */
    void updateConfigLive(const UserDspConfig& config) noexcept;

    /**
     * Resets biquad and crossfeed filter delay lines (called on seek, flush, or stream reopen).
     * When `unconfigure` is true, the next `configure()` cold-starts slew state even if sample
     * rate and channels match defaults.
     */
    void resetState(bool unconfigure = false) noexcept;

    [[nodiscard]] bool isActive() const noexcept { return active_; }
    [[nodiscard]] uint32_t activeStageFlags() const noexcept { return activeFlags_; }
    [[nodiscard]] int sampleRate() const noexcept { return sampleRate_; }
    [[nodiscard]] int channels() const noexcept { return channels_; }

    /**
     * Processes interleaved 64-bit PCM frames in-place through PEQ/Preamp, BS2B Crossfeed, and
     * Stereo Tools/Balance. Soft-limiting is exposed separately so USB Direct can apply 64-bit
     * software volume before final soft-clipping and TPDF quantization.
     */
    void processPreVolumeInPlace(double* interleaved, size_t frames) noexcept;

    /**
     * Applies the smooth -0.5 dBFS soft-clipper / limiter in-place if enabled and active.
     */
    void processLimiterInPlace(double* interleaved, size_t frames) const noexcept;

    /**
     * Processes Android Audio HAL PCM buffers (`PCM_16BIT`, `PCM_24BIT`, `PCM_32BIT`, `PCM_FLOAT`)
     * preserving the exact input PCM byte layout (with TPDF dither on 16/24-bit integer output).
     * Returns bytes produced into `dst`.
     */
    size_t processHalPcm(
        const uint8_t* src,
        uint8_t* dst,
        size_t frames,
        int pcmEncoding,
        bool ditherEnabled
    ) noexcept;

private:
    struct BiquadCoeffs {
        bool active = false;
        double b0 = 1.0;
        double b1 = 0.0;
        double b2 = 0.0;
        double a1 = 0.0;
        double a2 = 0.0;
    };

    struct BiquadChannelState {
        double z1 = 0.0;
        double z2 = 0.0;
    };

    struct Bs2bCoeffs {
        bool active = false;
        double b0Direct = 1.0;
        double b1Direct = 0.0;
        double b0Cross = 0.0;
        double b1Cross = 0.0;
        double a1 = 0.0;
    };

    struct Bs2bChannelState {
        double zDirect = 0.0;
        double zCross = 0.0;
    };

    void recomputeCoefficients(bool resetSlewToTarget) noexcept;
    void resetSpatialState() noexcept;
    void processSurroundInPlace(double* interleaved, size_t frames) noexcept;
    double nextTpdfDither() noexcept;

    int sampleRate_ = 48000;
    int channels_ = 2;
    bool configured_ = false;
    UserDspConfig config_{};
    bool active_ = false;
    uint32_t activeFlags_ = 0u;

    // ─── Smoothed Preamp & Balance Gains ───
    double targetPreampLinear_ = 1.0;
    double currentPreampLinear_ = 1.0;
    double targetLeftGain_ = 1.0;
    double targetRightGain_ = 1.0;
    double currentLeftGain_ = 1.0;
    double currentRightGain_ = 1.0;
    bool stereoToolsActive_ = false;
    bool limiterActive_ = false;

    // ─── 10-Band DF2T Biquads ───
    std::array<BiquadCoeffs, AUDIOPHILE_MAX_PEQ_BANDS> biquads_{};
    std::array<std::array<BiquadChannelState, AUDIOPHILE_MAX_CHANNELS>, AUDIOPHILE_MAX_PEQ_BANDS> biquadState_{};

    // ─── Complementary Bilinear BS2B Crossfeed ───
    Bs2bCoeffs bs2b_{};
    std::array<Bs2bChannelState, 2> bs2bState_{};

    // ─── 64-bit Sidechain-LPF Peak Compressor (Zero Heap Alloc) ───
    bool compressorActive_ = false;
    double compAttackCoeff_ = 0.0;
    double compReleaseCoeff_ = 0.0;
    double compRatio_ = 2.0;
    double compThresholdDb_ = -18.0;
    double compTargetMakeupLinear_ = 1.0;
    double compCurrentMakeupLinear_ = 1.0;
    bool compSidechainLpfActive_ = false;
    double compSidechainLpfAlpha_ = 1.0;
    std::array<double, AUDIOPHILE_MAX_CHANNELS> compSidechainState_{};
    double compGainDbSmoothed_ = 0.0;

    // ─── Surround Virtualizer (Headphones / BT / USB DAC Only) ───
    bool surroundActive_ = false;
    double surroundTargetWidth_ = 0.0;
    double surroundCurrentWidth_ = 0.0;
    double surroundBaseWidth_ = 1.0;
    double surroundMaxExtraWidth_ = 0.25;
    double surroundReflLpfAlpha_ = 0.35;
    double surroundReflLpfL_ = 0.0;
    double surroundReflLpfR_ = 0.0;
    BiquadCoeffs surroundSideHpf_{};
    BiquadChannelState surroundSideHpfState_{};
    BiquadCoeffs surroundSideAirShelf_{};
    BiquadChannelState surroundSideAirShelfState_{};

    bool earlyReflEnabled_ = false;
    size_t earlyReflWritePos_ = 0u;
    std::array<double, EARLY_REFL_BUFFER_FRAMES * 2u> earlyReflBuf_{};
    std::array<size_t, 3u> earlyReflTapsL_{};
    std::array<size_t, 3u> earlyReflTapsR_{};
    std::array<double, 3u> earlyReflGains_{};

    // ─── HAL Quantization TPDF PRNG & Fixed Scratch (Zero Heap Alloc) ───
    uint64_t halDitherState_ = 0x9E3779B97F4A7C15ULL;
    static constexpr size_t HAL_BLOCK_FRAMES = 512u;
    std::array<double, HAL_BLOCK_FRAMES * AUDIOPHILE_MAX_CHANNELS> halWorkBuf_{};
};
