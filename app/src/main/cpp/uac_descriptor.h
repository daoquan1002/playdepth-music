/** uac_descriptor — USB Audio Class (UAC 1.0 / 2.0 / 3.0) raw descriptor parser contracts. */
#pragma once

// ═══ Includes ═══
#include <cstddef>
#include <cstdint>
#include <vector>

// ═══ Constants ═══
constexpr uint16_t UAC_VERSION_1_0 = 0x0100u;
constexpr uint16_t UAC_VERSION_2_0 = 0x0200u;
constexpr uint16_t UAC_VERSION_3_0 = 0x0300u;

// ═══ Types & State ═══
enum class UacSyncType : uint8_t {
    NONE = 0,
    ASYNCHRONOUS = 1,
    ADAPTIVE [[maybe_unused]] = 2,
    SYNCHRONOUS [[maybe_unused]] = 3
};

enum class UacDsdFormat : uint8_t {
    NONE = 0,
    U8_MSB = 1,
    U32_BE = 2,
    U32_LE = 3
};

struct UacTerminalInfo {
    int terminalId = -1;
    uint16_t terminalType = 0;
    int sourceId = -1;
    int clockSourceId = -1;
    int clusterDescrId = 0;
    int channels = 2;
};

struct UacFeatureUnitInfo {
    int unitId = -1;
    int sourceId = -1;
    uint32_t masterControls = 0;
    std::vector<uint32_t> channelControls;
    bool hasMasterMute = false;
    bool hasMasterVolume = false;
    bool hasChannelMute = false;
    bool hasChannelVolume = false;
};

struct UacClockSourceInfo {
    int clockId = -1;
    uint8_t controls = 0;
    bool isProgrammable = false;
    std::vector<int> supportedSampleRates;
};

struct UacClockSelectorInfo {
    int selectorId = -1;
    std::vector<int> inputPinIds;
};

struct UacClockMultiplierInfo {
    int multiplierId = -1;
    int sourceClockId = -1;
};

struct UacStreamAltSetting {
    int interfaceNumber = -1;
    int alternateSetting = 0;
    int terminalLink = -1;
    int clockEntityId = -1;
    int clusterDescrId = 0;
    int channels = 2;
    int subslotSize = 2;
    int bitResolution = 16;
    uint8_t formatType = 1;
    uint32_t bmFormats = 0;
    bool isPcm = true;
    bool isDsd = false;
    UacDsdFormat dsdFormat = UacDsdFormat::NONE;
    uint8_t outEndpoint = 0;
    uint16_t maxPacketSize = 0;
    uint8_t interval = 1;
    bool hasSamFreqControl = true;
    UacSyncType syncType = UacSyncType::NONE;
    uint8_t feedbackEndpoint = 0;
    uint8_t feedbackInterval = 1;
    uint8_t feedbackRefresh = 0;
    uint8_t feedbackUsageType = 0;
    uint16_t feedbackMaxPacketSize = 0;
    std::vector<int> fixedSampleRates;
};

struct UacDeviceDescriptorInfo {
    uint8_t activeConfigValue = 1;
    uint16_t uacVersion = 0;
    bool isHighSpeed = true;
    bool isUac3Badd = false;
    int controlInterface = -1;
    int clockSourceId = -1;
    int clockSelectorId = -1;
    int featureUnitId = -1;
    bool hasHardwareMute = false;
    bool volumeMasterChannel = true;
    int maxSupportedChannels = 2;
    bool supportsNativeDsd = false;
    bool supportsDop = false;
    int maxDsdRate = 0;

    std::vector<int> playbackClockSourceIds;
    std::vector<UacTerminalInfo> inputTerminals;
    std::vector<UacTerminalInfo> outputTerminals;
    std::vector<UacFeatureUnitInfo> featureUnits;
    std::vector<UacClockSourceInfo> clockSources;
    std::vector<UacClockSelectorInfo> clockSelectors;
    std::vector<UacClockMultiplierInfo> clockMultipliers;
    std::vector<UacStreamAltSetting> streamAltSettings;
    std::vector<int> supportedSampleRates;
};

// ═══ Public API ═══
UacDeviceDescriptorInfo parseUacDescriptors(
    const uint8_t* data,
    size_t length,
    int targetConfigValue = -1
);

/**
 * Recomputes derived capability flags (`maxSupportedChannels`, `supportsNativeDsd`,
 * `supportsDop`, `maxDsdRate`) after runtime sample-rate queries complete for UAC 2.0/3.0.
 */
void finalizeUacCapabilities(UacDeviceDescriptorInfo& info);