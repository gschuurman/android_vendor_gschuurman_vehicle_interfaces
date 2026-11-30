/*
 * Copyright (C) 2026 gschuurman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#define LOG_TAG "sensors-vim3"

#include "McuLightSensor.h"

#include <IVhalClient.h>
#include <android-base/logging.h>

#include <chrono>
#include <thread>

namespace aidl::android::hardware::sensors {

using ::android::frameworks::automotive::vhal::IHalPropValue;
using ::android::frameworks::automotive::vhal::ISubscriptionCallback;
using ::android::frameworks::automotive::vhal::IVhalClient;
using ::android::frameworks::automotive::vhal::SubscribeOptionsBuilder;

// MCU_PROP_LUX in vendor/gschuurman/vehicle_interfaces/mcu/protocol/mcu_protocol.h
// (VENDOR | GLOBAL | INT32).
static constexpr int32_t kMcuPropLux = 0x21400603;

namespace {

class LuxCallback final : public ISubscriptionCallback {
  public:
    explicit LuxCallback(std::atomic<float>* lux) : mLux(lux) {}
    void onPropertyEvent(
            const std::vector<std::unique_ptr<IHalPropValue>>& values) override {
        for (const auto& v : values) {
            if (v->getPropId() != kMcuPropLux) continue;
            auto ints = v->getInt32Values();
            if (!ints.empty()) mLux->store(ints[0] < 0 ? -1.0f : static_cast<float>(ints[0]));
        }
    }
    void onPropertySetError(
            const std::vector<::android::frameworks::automotive::vhal::HalPropError>&) override {}

  private:
    std::atomic<float>* mLux;
};

}  // namespace

LuxSource& LuxSource::get() {
    static LuxSource instance;
    return instance;
}

void LuxSource::start() {
    if (mStarted.exchange(true)) return;
    std::thread([this] { run(); }).detach();
}

// Connects to the VHAL (retrying: it may start after us), subscribes to the lux property and
// reconnects if the VHAL dies.
void LuxSource::run() {
    using namespace std::chrono_literals;
    auto callback = std::make_shared<LuxCallback>(&mLux);
    while (true) {
        auto client = IVhalClient::tryCreate(/*startThreadPool=*/true);
        if (client == nullptr) {
            std::this_thread::sleep_for(2s);
            continue;
        }
        std::atomic_bool died{false};
        auto onDeath = std::make_shared<IVhalClient::OnBinderDiedCallbackFunc>(
                [&died] { died = true; });
        client->addOnBinderDiedCallback(onDeath);

        auto sub = client->getSubscriptionClient(callback);
        SubscribeOptionsBuilder opts(kMcuPropLux);
        auto res = sub->subscribe({opts.build()});
        if (!res.ok()) {
            LOG(WARNING) << "Cannot subscribe to the lux property: " << res.error().message();
            sub->unsubscribeAll();
            client->removeOnBinderDiedCallback(onDeath);
            std::this_thread::sleep_for(2s);
            continue;
        }
        // The subscription only delivers changes; fetch the current value once.
        auto cur = client->getValueSync(*client->createHalPropValue(kMcuPropLux));
        if (cur.ok()) {
            auto ints = cur.value()->getInt32Values();
            if (!ints.empty()) mLux = ints[0] < 0 ? -1.0f : static_cast<float>(ints[0]);
        }
        LOG(INFO) << "Subscribed to the MCU lux property";
        while (!died) std::this_thread::sleep_for(1s);
        LOG(WARNING) << "VHAL died, reconnecting";
        mLux = -1.0f;
        sub->unsubscribeAll();
    }
}

McuLightSensor::McuLightSensor(int32_t sensorHandle, ISensorsEventCallback* callback)
    : OnChangeSensor(callback) {
    LuxSource::get().start();
    mSensorInfo.sensorHandle = sensorHandle;
    mSensorInfo.name = "BH1750 Ambient Light Sensor";
    mSensorInfo.vendor = "ROHM";
    mSensorInfo.version = 1;
    mSensorInfo.type = SensorType::LIGHT;
    mSensorInfo.typeAsString = "";
    mSensorInfo.maxRange = 65535.0f;       // lux
    mSensorInfo.resolution = 1.0f;         // lux (the MCU reports whole lux)
    mSensorInfo.power = 0.12f;             // mA, BH1750 measuring
    mSensorInfo.minDelayUs = 200 * 1000;   // the MCU polls the BH1750 a few times per second
    mSensorInfo.maxDelayUs = kDefaultMaxDelayUs;
    mSensorInfo.fifoReservedEventCount = 0;
    mSensorInfo.fifoMaxEventCount = 0;
    mSensorInfo.requiredPermission = "";
    mSensorInfo.flags = static_cast<uint32_t>(SensorInfo::SENSOR_FLAG_BITS_ON_CHANGE_MODE);
}

std::vector<Sensor::Event> McuLightSensor::readEvents() {
    if (LuxSource::get().lux() < 0) return {};  // no sensor: no events
    return OnChangeSensor::readEvents();
}

void McuLightSensor::readEventPayload(EventPayload& payload) {
    payload.set<EventPayload::Tag::scalar>(LuxSource::get().lux());
}

}  // namespace aidl::android::hardware::sensors
