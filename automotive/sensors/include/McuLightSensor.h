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

#pragma once

#include "Sensor.h"

#include <atomic>

namespace aidl::android::hardware::sensors {

// Latest lux reported by the MCU's BH1750 through the vehicle HAL (vendor property
// MCU_PROP_LUX, 0x21400603). Fed by a VHAL client thread; -1 means "no sensor / no value yet".
class LuxSource {
  public:
    static LuxSource& get();
    float lux() const { return mLux.load(); }  // < 0: none
    void start();

  private:
    void run();
    std::atomic<float> mLux{-1.0f};
    std::atomic_bool mStarted{false};
};

// TYPE_LIGHT on-change sensor backed by the BH1750 on the peripheral board. A missing sensor
// produces no events (never a bogus 0 lux).
class McuLightSensor : public OnChangeSensor {
  public:
    McuLightSensor(int32_t sensorHandle, ISensorsEventCallback* callback);

  protected:
    std::vector<Event> readEvents() override;
    void readEventPayload(EventPayload& payload) override;
};

}  // namespace aidl::android::hardware::sensors
