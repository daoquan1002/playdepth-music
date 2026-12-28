/** audio_dsp_pipeline — Pure C++17 capability negotiation, Bit-Perfect/DSD framing, and Hi-Fi DSP. */
#pragma once

// ═══ Includes ═══
#include "audiophile_dsp.h"
#include "uac_descriptor.h"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <vector>

// ═══ ABI-Locked Enums & Flags (Must Match UsbDacNative.kt) ═══
enum class AudioInputEncoding : int {
    PCM_16BIT = 2,
    PCM_24BIT = 3,
    PCM_32BIT = 4,
    PCM_FLOAT = 5,
    DSD_U8 = 10,
    DSD_U32_BE = 11,
    DSD_U32_LE = 12
};

enum class OutputTransportMode : int {
    INACTIVE = 0,
    PCM_BIT_PERFECT = 1,
    PCM_DSP = 2,
    DOP = 3,
    NATIVE_DSD = 4,
    DSD_TO_PCM = 5
};

enum class DsdPlaybackMode : int {
    AUTO = 0,
    NATIVE = 1,
    DOP = 2,
    PCM_DECIMATE = 3
};

enum class ResamplerQuality : int {
    MEDIUM = 0,
    HIGH = 1,
    ULTRA = 2
};

enum DspStageFlags : uint32_t {
    DSP_STAGE_NONE = 0u,
    DSP_STAGE_RESAMPLER = 1u << 0,
    DSP_STAGE_DITHER_TPDF = 1u << 1,
    DSP_STAGE_DSD_TO_PCM = 1u << 2,
    DSP_STAGE_CHANNEL_DOWNMIX = 1u << 3,
    DSP_STAGE_CHANNEL_MONO_TO_STEREO = 1u << 4,
    DSP_STAGE_SW_VOLUME = 1u << 5,
    DSP_STAGE_DOP_PACKING = 1u << 6,
    DSP_STAGE_ZERO_PADDING = 1u << 7,
    DSP_STAGE_FLOAT_TO_PCM = 1u << 8,
    DSP_STAGE_PEQ = 1u << 9,
    DSP_STAGE_CROSSFEED = 1u << 10,
    DSP_STAGE_STEREO_TOOLS = 1u << 11,
    DSP_STAGE_LIMITER = 1u << 12,
    DSP_STAGE_COMPRESSOR = 1u << 13,
    DSP_STAGE_SURROUND = 1u << 15
};

// ═══ Negotiation & Configuration Contracts ═══
struct DspUserOptions {
    DsdPlaybackMode dsdMode = DsdPlaybackMode::AUTO;
    float dsdGainCompensationDb = 6.0f;
    bool ditherEnabled = true;
    ResamplerQuality resamplerQuality = ResamplerQuality::HIGH;
    UserDspConfig userDsp{};
};

struct StreamNegotiationRequest {
    int inputSampleRate = 48000;
    int inputChannels = 2;
    int preferredBitDepth = 24;
    AudioInputEncoding inputEncoding = AudioInputEncoding::PCM_16BIT;
    DspUserOptions options{};
};

struct NegotiatedStreamPlan {
    bool valid = false;
    UacStreamAltSetting selectedAlt{};
    int wireSampleRate = 0;
    int wireBitDepth = 0;
    int wireSubslotSize = 0;
    int wireChannels = 2;
    OutputTransportMode outputMode = OutputTransportMode::INACTIVE;
    uint32_t dspFlags = DSP_STAGE_NONE;
    int dsdDecimationFactor = 0;
};

// ═══ DSP Building Blocks (Pure C++17, Zero External Dependencies) ═══
class TpdfDitherGenerator {
public:
    explicit TpdfDitherGenerator(uint64_t seed = 0x9E3779B97F4A7C15ULL);
    void reset(uint64_t seed = 0x9E3779B97F4A7C15ULL);

    double nextTriangular();

private:
    uint64_t state_;
};

class PolyphaseResampler64 {
public:
    PolyphaseResampler64() = default;

    bool configure(int inputRate, int outputRate, int channels, ResamplerQuality quality);
    void reset();

    bool isActive() const { return active_; }
    size_t maxOutputFramesForInput(size_t inputFrames) const;
    size_t maxInputFramesForOutput(size_t maxOutputFrames) const;

    size_t process(const double* inInterleaved, size_t inFrames, double* outInterleaved, size_t maxOutFrames);

private:
    bool active_ = false;
    int channels_ = 2;
    int tapsPerPhase_ = 64;
    int numPhases_ = 256;
    double ratio_ = 1.0;
    double step_ = 1.0;
    double phaseAccum_ = 0.0;

    std::vector<double> polyphaseKernel_;
    std::vector<double> history_;
    std::vector<double> workBuf_;
};

class DsdToPcmDecimator {
public:
    DsdToPcmDecimator() = default;

    bool configure(int dsdBitRate, int targetPcmRate, int channels, float gainCompensationDb);
    void reset();

    int dsdBytesPerOutputFramePerChannel() const { return totalDecimation_ / 8; }

    /**
     * Decimates packed DSD_U8 byte frames (1 byte per channel per 8 DSD bits, interleaved by channel)
     * into 64-bit interleaved PCM frames. Returns number of output PCM frames produced.
     */
    size_t processDsdU8(
        const uint8_t* dsdBytes,
        size_t dsdByteFrames,
        double* outInterleavedPcm,
        size_t maxOutFrames
    );

private:
    struct HalfBandStage {
        int taps = 0;
        double centerCoeff = 0.5;
        std::vector<double> oddCoeffs;
        std::vector<double> history;
        std::vector<double> workBuf;
        bool emitPhase = false;
    };

    bool active_ = false;
    int channels_ = 2;
    int totalDecimation_ = 0;
    int stage1Decimation_ = 8;
    int stage1BytesPerStep_ = 1;
    int stage1LutBytes_ = 8;
    int stage1HistPos_ = 0;
    double gainLinear_ = 2.0;

    std::vector<double> stage1Lut_;
    std::vector<uint8_t> stage1History_;
    std::vector<HalfBandStage> halfBandStages_;
    std::vector<double> stageScratchA_;
    std::vector<double> stageScratchB_;

    bool hasPostFilter_ = false;
    int postFilterTaps_ = 0;
    double postFilterCenterCoeff_ = 0.0;
    std::vector<double> postFilterSymmetricCoeffs_;
    std::vector<double> postFilterHistory_;
    std::vector<double> postFilterWorkBuf_;
    std::vector<double> postFilterStageBuf_;
};

class ChannelMatrixProcessor {
public:
    ChannelMatrixProcessor() = default;

    void configure(int inputChannels, int outputChannels);
    bool isActive() const { return inputChannels_ != outputChannels_; }

    void process(const double* inInterleaved, double* outInterleaved, size_t frames) const;

private:
    int inputChannels_ = 2;
    int outputChannels_ = 2;
};

// ═══ Unified Pipeline Orchestrator ═══
class AudioDspPipeline {
public:
    AudioDspPipeline() = default;

    // ─── Capability Negotiation & Smart Bypass ───
    static NegotiatedStreamPlan negotiate(
        const UacDeviceDescriptorInfo& deviceInfo,
        const StreamNegotiationRequest& request
    );

    static int selectBestSampleRate(int sourceRate, const std::vector<int>& supportedRates);
    static bool isDsdEncoding(AudioInputEncoding encoding);
    static int inputBytesPerSampleOrBlock(AudioInputEncoding encoding);

    // ─── Stream Configuration (Producer/Control Thread) ───
    bool configure(const StreamNegotiationRequest& request, const NegotiatedStreamPlan& plan);
    void updateUserDspLive(const UserDspConfig& config);
    void reset();
    void clearPlan();

    // ─── 64-bit Software Volume With 0 dB Hard-Bypass ───
    void setHardwareVolumeActive(bool hwVolActive);
    void setSoftwareGainLinear(double linearGain);
    bool isSoftwareVolumeBypassed() const;
    bool isSoftwareVolumeBlockBypassed() const;
    bool isUserDspActive() const { return userDspEngine_.isActive(); }

    const NegotiatedStreamPlan& plan() const { return plan_; }
    AudioInputEncoding inputEncoding() const noexcept { return request_.inputEncoding; }
    uint32_t activeDspFlags() const;

    /**
     * Converts input PCM or DSD bytes into the active USB wire format.
     *
     * @param inputData Input byte buffer from Media3 / decoder.
     * @param inputBytes Input byte count available.
     * @param maxWireBytes Upper bound on wire bytes that fit in the SPSC ring buffer.
     * @param outInputBytesConsumed Exact bytes consumed from `inputData`.
     * @param outWireData Pointer to produced wire bytes (may alias `inputData` on bit-perfect zero-copy fast path).
     * @return Number of valid wire bytes pointed to by `outWireData`.
     */
    size_t processToWire(
        const uint8_t* inputData,
        size_t inputBytes,
        size_t maxWireBytes,
        size_t& outInputBytesConsumed,
        const uint8_t*& outWireData
    );

private:
    size_t processPcmFastPath(
        const uint8_t* inputData,
        size_t inputBytes,
        size_t maxWireBytes,
        size_t& outInputBytesConsumed,
        const uint8_t*& outWireData
    );

    size_t processPcmDspPath(
        const uint8_t* inputData,
        size_t inputBytes,
        size_t maxWireBytes,
        size_t& outInputBytesConsumed,
        const uint8_t*& outWireData
    );

    size_t processDopPath(
        const uint8_t* inputData,
        size_t inputBytes,
        size_t maxWireBytes,
        size_t& outInputBytesConsumed,
        const uint8_t*& outWireData
    );

    size_t processNativeDsdPath(
        const uint8_t* inputData,
        size_t inputBytes,
        size_t maxWireBytes,
        size_t& outInputBytesConsumed,
        const uint8_t*& outWireData
    );

    size_t processDsdToPcmPath(
        const uint8_t* inputData,
        size_t inputBytes,
        size_t maxWireBytes,
        size_t& outInputBytesConsumed,
        const uint8_t*& outWireData
    );

    void quantizeAndPackWire(const double* srcInterleaved, size_t frames, uint8_t* dstWire);
    void applySoftwareVolumeRamp(double* interleavedSamples, size_t frames, size_t channels);

    StreamNegotiationRequest request_{};
    NegotiatedStreamPlan plan_{};
    bool configured_ = false;

    std::atomic<bool> hwVolumeActive_{false};
    std::atomic<double> softwareGainLinear_{1.0};
    double currentSoftwareGain_ = 1.0;

    TpdfDitherGenerator dither_;
    PolyphaseResampler64 resampler_;
    DsdToPcmDecimator dsdDecimator_;
    ChannelMatrixProcessor channelMatrix_;
    AudiophileDspEngine userDspEngine_;

    uint8_t dopMarkerToggle_ = 0x05u;

    std::vector<uint8_t> dsdUnpackScratch_;
    std::vector<double> stageBufA_;
    std::vector<double> stageBufB_;
    std::vector<uint8_t> wireOutScratch_;
};