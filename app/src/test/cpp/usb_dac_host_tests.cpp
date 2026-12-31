/** usb_dac_host_tests — Host C++17 unit tests for UAC parser, clock sync, ring buffer, and DSP. */

// ═══ Includes ═══
#include "audio_dsp_pipeline.h"
#include "audiophile_dsp.h"
#include "clock_sync.h"
#include "spsc_ring_buffer.h"
#include "uac_descriptor.h"

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

// ═══ Minimal Test Harness ═══
namespace {

int gTestsRun = 0;
int gTestsFailed = 0;

void failAt(const char* expr, int line) {
    std::fprintf(stderr, "[FAIL] Line %d: %s\n", line, expr);
    ++gTestsFailed;
}

#define CHECK_TRUE(cond) \
    do { \
        ++gTestsRun; \
        if (!(cond)) failAt(#cond, __LINE__); \
    } while (0)

#define CHECK_NEAR(actual, expected, eps) \
    do { \
        ++gTestsRun; \
        const double actVal = static_cast<double>(actual); \
        const double expVal = static_cast<double>(expected); \
        if (!std::isfinite(actVal) || std::fabs(actVal - expVal) > (eps)) { \
            std::fprintf(stderr, "[FAIL] Line %d: expected %.6f +- %.6f, got %.6f\n", __LINE__, expVal, (eps), actVal); \
            ++gTestsFailed; \
        } \
    } while (0)

void appendLe16(std::vector<uint8_t>& buf, uint16_t v) {
    buf.push_back(static_cast<uint8_t>(v & 0xFFu));
    buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
}

void writeUacConfigTotalLen(std::vector<uint8_t>& cfg, size_t cfgStart) {
    const auto totalLen = static_cast<uint16_t>(cfg.size() - cfgStart);
    cfg[cfgStart + 2] = static_cast<uint8_t>(totalLen & 0xFFu);
    cfg[cfgStart + 3] = static_cast<uint8_t>((totalLen >> 8) & 0xFFu);
}

std::vector<uint8_t> buildUac2TestDescriptors() {
    std::vector<uint8_t> d;
    d.insert(d.end(), { 18, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 64 });
    appendLe16(d, 0x20B1u);
    appendLe16(d, 0x3008u);
    appendLe16(d, 0x0100u);
    d.insert(d.end(), { 0, 0, 0, 1 });

    const size_t cfgStart = d.size();
    d.insert(d.end(), { 9, 0x02, 0, 0, 2, 1, 0, 0x80, 50 });

    d.insert(d.end(), { 9, 0x04, 0, 0, 0, 0x01, 0x01, 0x20, 0 });
    d.insert(d.end(), { 9, 0x24, 0x01, 0x00, 0x02, 0x01, 0, 0, 0 });
    const size_t acHeaderLenIdx = d.size() - 3;

    const size_t csEntitiesStart = d.size();
    d.insert(d.end(), { 8, 0x24, 0x0A, 10, 0x03, 0x07, 0x00, 0 });
    d.insert(d.end(), { 17, 0x24, 0x02, 1, 0x01, 0x01, 0, 10, 2, 0x03, 0x00, 0x00, 0x00, 0, 0x00, 0x00, 0 });
    d.insert(d.end(), { 18, 0x24, 0x06, 2, 1, 0x0F, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0 });
    d.insert(d.end(), { 12, 0x24, 0x03, 3, 0x01, 0x03, 0, 2, 10, 0x00, 0x00, 0 });
    const auto acTotalLen = static_cast<uint16_t>(9 + (d.size() - csEntitiesStart));
    d[acHeaderLenIdx] = static_cast<uint8_t>(acTotalLen & 0xFFu);
    d[acHeaderLenIdx + 1] = static_cast<uint8_t>((acTotalLen >> 8) & 0xFFu);

    d.insert(d.end(), { 9, 0x04, 1, 0, 0, 0x01, 0x02, 0x20, 0 });
    d.insert(d.end(), { 9, 0x04, 1, 1, 2, 0x01, 0x02, 0x20, 0 });
    d.insert(d.end(), { 16, 0x24, 0x01, 1, 0x00, 0x01, 0x01, 0x00, 0x00, 0x00, 2, 0x03, 0x00, 0x00, 0x00, 0 });
    d.insert(d.end(), { 6, 0x24, 0x02, 0x01, 4, 24 });
    d.insert(d.end(), { 7, 0x05, 0x01, 0x05 });
    appendLe16(d, 256);
    d.push_back(1);
    d.insert(d.end(), { 8, 0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00 });
    d.insert(d.end(), { 7, 0x05, 0x81, 0x11 });
    appendLe16(d, 4);
    d.push_back(4);

    d.insert(d.end(), { 9, 0x04, 1, 2, 2, 0x01, 0x02, 0x20, 0 });
    d.insert(d.end(), { 16, 0x24, 0x01, 1, 0x00, 0x01, 0x01, 0x00, 0x00, 0x00, 2, 0x03, 0x00, 0x00, 0x00, 0 });
    d.insert(d.end(), { 6, 0x24, 0x02, 0x01, 4, 32 });
    d.insert(d.end(), { 7, 0x05, 0x01, 0x05 });
    appendLe16(d, 512);
    d.push_back(1);
    d.insert(d.end(), { 8, 0x25, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00 });
    d.insert(d.end(), { 7, 0x05, 0x81, 0x11 });
    appendLe16(d, 4);
    d.push_back(4);

    writeUacConfigTotalLen(d, cfgStart);
    return d;
}

std::vector<uint8_t> buildUac3ClusterTestDescriptors() {
    std::vector<uint8_t> d;
    d.insert(d.end(), { 18, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 64 });
    appendLe16(d, 0x040Du);
    appendLe16(d, 0x0001u);
    appendLe16(d, 0x0100u);
    d.insert(d.end(), { 0, 0, 0, 1 });

    const size_t cfgStart = d.size();
    d.insert(d.end(), { 9, 0x02, 0, 0, 2, 1, 0, 0x80, 50 });
    d.insert(d.end(), { 9, 0x04, 0, 0, 0, 0x01, 0x01, 0x30, 0 });
    d.insert(d.end(), { 9, 0x24, 0x01, 0x00, 0x03, 0x00, 0, 0, 0 });
    const size_t acTotalIdx = d.size() - 4;
    const size_t acEntitiesStart = d.size();

    d.insert(d.end(), { 12, 0x24, 0x0C, 10, 0x03, 0x00, 0x00, 0x00, 0x07, 0x00, 0x00, 0x00 });
    d.insert(d.end(), { 8, 0x26, 0x01, 0, 0x01, 0x00, 6, 0x00 });
    d.insert(d.end(), { 16, 0x24, 0x02, 1, 0x01, 0x01, 0, 10, 1, 0x00, 0x00, 0, 0, 0, 0, 0 });
    const auto acTotalLen = static_cast<uint16_t>(9 + (d.size() - acEntitiesStart));
    d[acTotalIdx] = static_cast<uint8_t>(acTotalLen & 0xFFu);
    d[acTotalIdx + 1] = static_cast<uint8_t>((acTotalLen >> 8) & 0xFFu);

    d.insert(d.end(), { 9, 0x04, 1, 0, 0, 0x01, 0x02, 0x30, 0 });
    d.insert(d.end(), { 9, 0x04, 1, 1, 1, 0x01, 0x02, 0x30, 0 });
    d.insert(d.end(), { 22, 0x24, 0x01, 1, 0x00, 0x01, 0, 0, 0x01, 0x00, 1, 0x00, 0, 0, 0, 0, 0, 0, 4, 32, 0, 0 });
    d.insert(d.end(), { 7, 0x05, 0x01, 0x05 });
    appendLe16(d, 512);
    d.push_back(1);

    writeUacConfigTotalLen(d, cfgStart);
    return d;
}

std::vector<uint8_t> buildUac1TestDescriptors() {
    std::vector<uint8_t> d;
    d.insert(d.end(), { 18, 0x01, 0x10, 0x01, 0x00, 0x00, 0x00, 64 });
    appendLe16(d, 0x1234u);
    appendLe16(d, 0x5678u);
    appendLe16(d, 0x0100u);
    d.insert(d.end(), { 0, 0, 0, 1 });

    const size_t cfgStart = d.size();
    d.insert(d.end(), { 9, 0x02, 0, 0, 2, 1, 0, 0x80, 50 });
    d.insert(d.end(), { 9, 0x04, 0, 0, 0, 0x01, 0x01, 0x00, 0 });
    d.insert(d.end(), { 9, 0x24, 0x01, 0x00, 0x01, 21, 0x00, 1, 1 });
    d.insert(d.end(), { 12, 0x24, 0x02, 1, 0x01, 0x01, 0, 2, 0x03, 0x00, 0, 0 });

    d.insert(d.end(), { 9, 0x04, 1, 0, 0, 0x01, 0x02, 0x00, 0 });
    d.insert(d.end(), { 9, 0x04, 1, 1, 1, 0x01, 0x02, 0x00, 0 });
    d.insert(d.end(), { 7, 0x24, 0x01, 1, 1, 0x01, 0x00 });
    d.insert(d.end(), { 11, 0x24, 0x02, 0x01, 2, 2, 16, 1, 0x80, 0xBB, 0x00 });
    d.insert(d.end(), { 9, 0x05, 0x01, 0x09, 0xC0, 0x00, 1, 0, 0 });

    writeUacConfigTotalLen(d, cfgStart);
    return d;
}

void writeU32Le(uint8_t* dst, uint32_t v) {
    dst[0] = static_cast<uint8_t>(v & 0xFFu);
    dst[1] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    dst[2] = static_cast<uint8_t>((v >> 16) & 0xFFu);
    dst[3] = static_cast<uint8_t>((v >> 24) & 0xFFu);
}

void writeU24Le(uint8_t* dst, uint32_t v) {
    dst[0] = static_cast<uint8_t>(v & 0xFFu);
    dst[1] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    dst[2] = static_cast<uint8_t>((v >> 16) & 0xFFu);
}

ClockSyncConfig makeAsyncHsConfig(int rate) {
    ClockSyncConfig cfg;
    cfg.sampleRate = rate;
    cfg.isHighSpeed = true;
    cfg.outInterval = 1;
    cfg.syncType = 1;
    cfg.hasExplicitFeedback = true;
    cfg.feedbackInterval = 4;
    cfg.packetsPerFeedbackUrb = 1;
    cfg.uacVersion = UAC_VERSION_2_0;
    return cfg;
}

void lockClockSyncEngine(ClockSyncEngine& eng, int rate, int64_t& nowMs) {
    uint8_t fb[4]{};
    const auto q16 = static_cast<uint32_t>(std::llround((static_cast<double>(rate) / 8000.0) * 65536.0));
    writeU32Le(fb, q16);
    bool firstLock = false;
    bool wdTripped = false;
    bool relocked = false;
    for (int i = 0; i < 48; ++i) {
        nowMs += 4;
        eng.onFeedbackPacketReceived(fb, 4, 0, 0, nowMs, firstLock, wdTripped, &relocked);
        if (firstLock || relocked) {
            break;
        }
    }
}

// ═══ Test Suites ═══
void testUacDescriptors() {
    const auto emptyInfo = parseUacDescriptors(nullptr, 0u);
    CHECK_TRUE(emptyInfo.streamAltSettings.empty());

    const uint8_t truncated[4]{ 18, 0x01, 0x00, 0x02 };
    const auto truncInfo = parseUacDescriptors(truncated, sizeof(truncated));
    CHECK_TRUE(truncInfo.streamAltSettings.empty());

    auto uac2 = buildUac2TestDescriptors();
    auto info2 = parseUacDescriptors(uac2.data(), uac2.size(), 1);
    CHECK_TRUE(info2.uacVersion == UAC_VERSION_2_0);
    CHECK_TRUE(info2.controlInterface == 0);
    CHECK_TRUE(info2.clockSourceId == 10);
    CHECK_TRUE(info2.featureUnitId == 2);
    CHECK_TRUE(info2.hasHardwareMute);
    CHECK_TRUE(info2.streamAltSettings.size() == 2u);
    info2.clockSources[0].supportedSampleRates = { 44100, 48000, 96000, 176400, 192000 };
    info2.supportedSampleRates = info2.clockSources[0].supportedSampleRates;
    finalizeUacCapabilities(info2);
    CHECK_TRUE(info2.maxSupportedChannels == 2);
    CHECK_TRUE(info2.supportsDop);
    CHECK_TRUE(info2.supportedSampleRates.size() == 5u);

    auto uac3 = buildUac3ClusterTestDescriptors();
    auto info3 = parseUacDescriptors(uac3.data(), uac3.size(), 1);
    CHECK_TRUE(info3.uacVersion == UAC_VERSION_3_0);
    CHECK_TRUE(info3.streamAltSettings.size() == 1u);
    CHECK_TRUE(info3.streamAltSettings[0].clusterDescrId == 1);
    CHECK_TRUE(info3.streamAltSettings[0].subslotSize == 4);
    CHECK_TRUE(info3.streamAltSettings[0].bitResolution == 32);

    auto uac1 = buildUac1TestDescriptors();
    auto info1 = parseUacDescriptors(uac1.data(), uac1.size(), 1);
    CHECK_TRUE(info1.uacVersion == UAC_VERSION_1_0);
    CHECK_TRUE(info1.streamAltSettings.size() == 1u);
    CHECK_TRUE(info1.streamAltSettings[0].fixedSampleRates.size() == 1u);
    CHECK_TRUE(info1.streamAltSettings[0].fixedSampleRates[0] == 48000);
}

void testClockSyncEngine() {
    uint8_t fbHs[4]{};
    writeU32Le(fbHs, 6u << 16);
    double decoded = 0.0;
    FeedbackDecodeKind kind = FeedbackDecodeKind::INVALID;
    CHECK_TRUE(ClockSyncEngine::decodeFeedbackSamples(fbHs, 4, true, 1, 6.0, decoded, true, 0.01, &kind));
    CHECK_NEAR(decoded, 6.0, 1e-6);
    CHECK_TRUE(kind == FeedbackDecodeKind::DIRECT);

    uint8_t fbFs[3]{};
    writeU24Le(fbFs, 48u << 14);
    CHECK_TRUE(ClockSyncEngine::decodeFeedbackSamples(fbFs, 3, false, 1, 48.0, decoded, true, 0.01, &kind));
    CHECK_NEAR(decoded, 48.0, 1e-6);

    ClockSyncEngine eng;
    eng.configure(makeAsyncHsConfig(48000));
    int64_t nowMs = 1000;
    lockClockSyncEngine(eng, 48000, nowMs);
    CHECK_TRUE(eng.snapshot().feedbackLocked);
    CHECK_TRUE(eng.snapshot().activeMode == ClockSyncMode::ASYNC_FEEDBACK);

    bool trippedAfterTimeouts = false;
    for (int i = 0; i < 4; ++i) {
        nowMs += 50;
        if (eng.onFeedbackTimeout(nowMs, true)) {
            trippedAfterTimeouts = true;
            break;
        }
    }
    CHECK_TRUE(trippedAfterTimeouts);
    CHECK_TRUE(!eng.snapshot().feedbackLocked);
    CHECK_TRUE(eng.snapshot().activeMode == ClockSyncMode::WATCHDOG_FALLBACK);
    CHECK_TRUE(eng.snapshot().watchdogTrips == 1);

    uint8_t fbValid[4]{};
    writeU32Le(fbValid, 6u << 16);
    bool firstLock = false;
    bool wdTripped = false;
    bool relocked = false;
    for (int i = 0; i < 20; ++i) {
        nowMs += 4;
        eng.onFeedbackPacketReceived(fbValid, 4, 0, 0, nowMs, firstLock, wdTripped, &relocked);
        if (relocked) break;
    }
    CHECK_TRUE(relocked);
    CHECK_TRUE(eng.snapshot().feedbackLocked);
    CHECK_TRUE(eng.snapshot().activeMode == ClockSyncMode::ASYNC_FEEDBACK);

    bool trippedAfterZlp = false;
    for (int t = 0; t < 30; ++t) {
        nowMs += 200;
        eng.onFeedbackPacketReceived(nullptr, 0u, 0, 0, nowMs, firstLock, wdTripped, &relocked);
        if (wdTripped) {
            trippedAfterZlp = true;
            break;
        }
    }
    CHECK_TRUE(trippedAfterZlp);
    CHECK_TRUE(!eng.snapshot().feedbackLocked);
    CHECK_TRUE(eng.snapshot().watchdogTrips == 2);

    ClockSyncEngine errEng;
    errEng.configure(makeAsyncHsConfig(48000));
    int64_t errNow = 5000;
    lockClockSyncEngine(errEng, 48000, errNow);
    CHECK_TRUE(errEng.snapshot().feedbackLocked);
    for (int i = 0; i < 20; ++i) {
        errNow += 4;
        CHECK_TRUE(!errEng.onFeedbackSubmitError(errNow, -19));
    }
    CHECK_TRUE(errEng.snapshot().feedbackLocked);
    errNow += 4;
    errEng.onFeedbackPacketReceived(fbValid, 4, 0, 0, errNow, firstLock, wdTripped, &relocked);
    CHECK_TRUE(!wdTripped);
    bool trippedOnBurst = false;
    for (int i = 0; i < 40; ++i) {
        errNow += 4;
        if (errEng.onFeedbackSubmitError(errNow, -19)) {
            trippedOnBurst = true;
            break;
        }
    }
    CHECK_TRUE(trippedOnBurst);
    CHECK_TRUE(errEng.snapshot().activeMode == ClockSyncMode::WATCHDOG_FALLBACK);
}

void testSpscRingBuffer() {
    SpscRingBuffer ring;
    CHECK_TRUE(computeRingBufferCapacityBytes(1024u) == SPSC_MIN_CAPACITY_BYTES);
    CHECK_TRUE(ring.allocate(SPSC_MIN_CAPACITY_BYTES));
    CHECK_TRUE(ring.isAllocated());
    CHECK_TRUE(ring.capacity() == SPSC_MIN_CAPACITY_BYTES);

    std::vector<uint8_t> block(1024 * 1024, 0x5Au);
    for (int i = 0; i < 3; ++i) {
        CHECK_TRUE(ring.write(block.data(), block.size()) == block.size());
    }
    std::vector<uint8_t> sink(3 * 1024 * 1024, 0u);
    CHECK_TRUE(ring.readAligned(sink.data(), sink.size(), 8u) == sink.size());
    CHECK_TRUE(ring.availableBytes() == 0u);

    std::vector<uint8_t> wrapPattern(2 * 1024 * 1024);
    for (size_t i = 0; i < wrapPattern.size(); ++i) {
        wrapPattern[i] = static_cast<uint8_t>((i * 7u + 3u) & 0xFFu);
    }
    CHECK_TRUE(ring.write(wrapPattern.data(), wrapPattern.size()) == wrapPattern.size());
    CHECK_TRUE(ring.availableBytes() == wrapPattern.size());

    std::vector<uint8_t> readBack(wrapPattern.size() + 64u, 0u);
    const size_t readBytes = ring.readAligned(readBack.data(), wrapPattern.size() - 8u, 8u);
    CHECK_TRUE(readBytes == (wrapPattern.size() - 8u));
    CHECK_TRUE(std::memcmp(readBack.data(), wrapPattern.data(), readBytes) == 0);
    CHECK_TRUE(ring.availableBytes() == 8u);
    CHECK_TRUE(ring.readAligned(readBack.data(), 16u, 8u) == 8u);

    uint8_t oddTail[13]{ 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13 };
    CHECK_TRUE(ring.write(oddTail, sizeof(oddTail)) == sizeof(oddTail));
    CHECK_TRUE(ring.readAligned(readBack.data(), 64u, 8u) == 8u);
    CHECK_TRUE(ring.availableBytes() == 5u);

    ring.requestFlush(true);
    CHECK_TRUE(ring.availableBytes() == 0u);
    CHECK_TRUE(ring.applyPendingFlush());
    CHECK_TRUE(ring.availableBytesConsumer() == 0u);

    ring.release();
    CHECK_TRUE(!ring.isAllocated());
}

void testAudioDspPipeline() {
    auto uac2 = buildUac2TestDescriptors();
    auto info = parseUacDescriptors(uac2.data(), uac2.size(), 1);
    info.clockSources[0].supportedSampleRates = { 44100, 48000, 96000, 176400, 192000 };
    info.supportedSampleRates = info.clockSources[0].supportedSampleRates;
    finalizeUacCapabilities(info);

    StreamNegotiationRequest bpReq;
    bpReq.inputSampleRate = 96000;
    bpReq.inputChannels = 2;
    bpReq.preferredBitDepth = 32;
    bpReq.inputEncoding = AudioInputEncoding::PCM_32BIT;

    const auto bpPlan = AudioDspPipeline::negotiate(info, bpReq);
    CHECK_TRUE(bpPlan.valid);
    CHECK_TRUE(bpPlan.outputMode == OutputTransportMode::PCM_BIT_PERFECT);
    CHECK_TRUE(bpPlan.wireSampleRate == 96000);
    CHECK_TRUE(bpPlan.wireBitDepth == 32);

    AudioDspPipeline pipeline;
    pipeline.setHardwareVolumeActive(true);
    CHECK_TRUE(pipeline.configure(bpReq, bpPlan));

    std::vector<uint8_t> pcm32(64, 0x11u);
    size_t consumed = 0;
    const uint8_t* wireOut = nullptr;
    const size_t wireBytes = pipeline.processToWire(pcm32.data(), pcm32.size(), 4096u, consumed, wireOut);
    CHECK_TRUE(consumed == pcm32.size());
    CHECK_TRUE(wireBytes == pcm32.size());
    CHECK_TRUE(wireOut == pcm32.data());

    StreamNegotiationRequest padReq;
    padReq.inputSampleRate = 96000;
    padReq.inputChannels = 2;
    padReq.preferredBitDepth = 24;
    padReq.inputEncoding = AudioInputEncoding::PCM_24BIT;
    const auto padPlan = AudioDspPipeline::negotiate(info, padReq);
    CHECK_TRUE(padPlan.valid);
    CHECK_TRUE(padPlan.outputMode == OutputTransportMode::PCM_BIT_PERFECT);
    CHECK_TRUE(pipeline.configure(padReq, padPlan));
    std::vector<uint8_t> pcm24(60, 0x22u);
    const size_t paddedBytes = pipeline.processToWire(pcm24.data(), pcm24.size(), 4096u, consumed, wireOut);
    CHECK_TRUE(consumed == pcm24.size());
    CHECK_TRUE(paddedBytes == 80u);

    StreamNegotiationRequest dopReq;
    dopReq.inputSampleRate = 2822400;
    dopReq.inputChannels = 2;
    dopReq.preferredBitDepth = 24;
    dopReq.inputEncoding = AudioInputEncoding::DSD_U8;
    dopReq.options.dsdMode = DsdPlaybackMode::DOP;
    const auto dopPlan = AudioDspPipeline::negotiate(info, dopReq);
    CHECK_TRUE(dopPlan.valid);
    CHECK_TRUE(dopPlan.outputMode == OutputTransportMode::DOP);

    CHECK_TRUE(pipeline.configure(dopReq, dopPlan));
    std::vector<uint8_t> dsdBytes(64, 0x55u);
    const size_t dopWire = pipeline.processToWire(dsdBytes.data(), dsdBytes.size(), 4096u, consumed, wireOut);
    CHECK_TRUE(consumed == dsdBytes.size());
    CHECK_TRUE(dopWire > 0u);

    PolyphaseResampler64 resampler;
    CHECK_TRUE(resampler.configure(44100, 48000, 2, ResamplerQuality::HIGH));
    std::vector<double> inSine(882u * 2u, 0.0);
    for (size_t f = 0; f < 882u; ++f) {
        const double v = 0.5 * std::sin((2.0 * 3.14159265358979323846 * 1000.0 * static_cast<double>(f)) / 44100.0);
        inSine[f * 2u] = v;
        inSine[f * 2u + 1u] = v;
    }
    std::vector<double> outSine(resampler.maxOutputFramesForInput(882u) * 2u, 0.0);
    const size_t outFrames = resampler.process(inSine.data(), 882u, outSine.data(), outSine.size() / 2u);
    CHECK_TRUE(outFrames > 900u);
    double maxAbs = 0.0;
    for (size_t i = 0; i < outFrames * 2u; ++i) {
        CHECK_TRUE(std::isfinite(outSine[i]));
        maxAbs = std::max(maxAbs, std::fabs(outSine[i]));
    }
    CHECK_TRUE(maxAbs > 0.35 && maxAbs < 0.70);

    DsdToPcmDecimator decimator;
    CHECK_TRUE(decimator.configure(2822400, 88200, 2, 6.0f));
    std::vector<uint8_t> dsdIdle(256u * 2u, 0x55u);
    std::vector<double> decOut(128u * 2u, 0.0);
    const size_t decFrames = decimator.processDsdU8(dsdIdle.data(), 256u, decOut.data(), 128u);
    CHECK_TRUE(decFrames > 0u);
    for (size_t i = 0; i < decFrames * 2u; ++i) {
        CHECK_TRUE(std::isfinite(decOut[i]) && std::fabs(decOut[i]) < 0.1);
    }
}

void testAudiophileDsp() {
    UserDspConfig cfg;
    cfg.masterEnabled = true;
    cfg.peqEnabled = true;
    cfg.preampDb = -3.0f;
    cfg.bands[0].enabled = true;
    cfg.bands[0].type = PeqFilterType::PEAKING;
    cfg.bands[0].freqHz = 1000.0f;
    cfg.bands[0].gainDb = 3.0f;
    cfg.bands[0].q = 1.0f;
    cfg.crossfeedEnabled = true;
    cfg.compressorEnabled = true;
    cfg.surroundEnabled = true;
    cfg.limiterEnabled = true;
    cfg.outputDeviceCode = DSP_OUTPUT_USB_DAC;

    AudiophileDspEngine engine;
    engine.configure(48000, 2, cfg);
    CHECK_TRUE(engine.isActive());
    const uint32_t expectedFlags = DSP_STAGE_PEQ | DSP_STAGE_CROSSFEED | DSP_STAGE_COMPRESSOR | DSP_STAGE_SURROUND | DSP_STAGE_LIMITER;
    CHECK_TRUE((engine.activeStageFlags() & expectedFlags) == expectedFlags);

    std::vector<double> samples(512u * 2u);
    for (size_t f = 0; f < 512u; ++f) {
        const double v = 2.5 * std::sin((2.0 * 3.14159265358979323846 * 1000.0 * static_cast<double>(f)) / 48000.0);
        samples[f * 2u] = v;
        samples[f * 2u + 1u] = v;
    }
    engine.processPreVolumeInPlace(samples.data(), 512u);
    engine.processLimiterInPlace(samples.data(), 512u);
    for (double s : samples) {
        CHECK_TRUE(std::isfinite(s) && std::fabs(s) <= 1.0);
    }

    std::vector<uint8_t> halIn(256u * 4u, 0u);
    std::vector<uint8_t> halOut(256u * 4u, 0u);
    for (size_t i = 0; i < 256u * 2u; ++i) {
        const auto s16 = static_cast<int16_t>((i % 32u) * 512);
        halIn[i * 2u] = static_cast<uint8_t>(s16 & 0xFF);
        halIn[i * 2u + 1u] = static_cast<uint8_t>((s16 >> 8) & 0xFF);
    }
    const size_t outBytes = engine.processHalPcm(
        halIn.data(),
        halOut.data(),
        256u,
        static_cast<int>(AudioInputEncoding::PCM_16BIT),
        true
    );
    CHECK_TRUE(outBytes == halOut.size());
}

}

int main() {
    testUacDescriptors();
    testClockSyncEngine();
    testSpscRingBuffer();
    testAudioDspPipeline();
    testAudiophileDsp();

    std::printf("usb_dac_host_tests: %d checks, %d failed\n", gTestsRun, gTestsFailed);
    return (gTestsFailed == 0) ? 0 : 1;
}
