cmake_minimum_required(VERSION 3.13)

# Car radio peripheral board firmware (RP2350B, board rev 0.6).
# Build: see README.md. Needs the Pico SDK 2.x (PICO_SDK_PATH, or PICO_SDK_FETCH_FROM_GIT=1).
set(PICO_PLATFORM rp2350-arm-s)
set(PICO_BOARD carradio_rev06)
set(PICO_BOARD_HEADER_DIRS ${CMAKE_CURRENT_LIST_DIR}/boards)

include(pico_sdk_import.cmake)

project(carradio_mcu C CXX ASM)
set(CMAKE_C_STANDARD 11)

pico_sdk_init()

# Firmware version (MCU_MSG_INFO). The IMAGE_DEF version the bootrom compares between the
# A and B slots is the INVERSE (0xFFFF - x): a newer firmware is a bootrom "downgrade".
# That keeps every step of a try-before-you-buy update safe (checked on the bench):
#  - a normal boot picks the higher bootrom version = the old, bought image. With the new
#    TBYB image higher instead, a reset before the buy ends in BOOTSEL (no fallback).
#  - the flash-update boot prefers the freshly written slot regardless of version
#  - explicit_buy of a downgrade erases the other slot's first sector: only the new boots
# Equal versions are never staged (no defined winner).
set(FW_MAJOR 0)
set(FW_MINOR 3)
if (NOT DEFINED FW_PATCH)
    set(FW_PATCH 0)
endif()
math(EXPR FW_IMAGE_MAJOR "65535 - ${FW_MAJOR}")
math(EXPR FW_IMAGE_MINOR "65535 - (${FW_MINOR} * 256 + ${FW_PATCH})")

# Two images from the same sources, both hashed (the bootrom refuses a corrupt one):
#   carradio_mcu       plain, for BOOTSEL/SWD installs (no fallback slot to return to)
#   carradio_mcu_tbyb  try-before-you-buy, staged into the other A/B slot from Android
#                      (/vendor/etc/mcu/mcu.bin); runs once and must buy itself
function(carradio_firmware TARGET TBYB)
    set(extra_defs ${ARGN})
    add_executable(${TARGET}
        src/main.c
        src/fw_update.c
        src/power_sm.c
        src/nmea.c
        src/periph.c
        src/usb_link.c
        src/usb_descriptors.c
    )
    target_include_directories(${TARGET} PRIVATE
        src
        ${CMAKE_CURRENT_LIST_DIR}/../protocol
    )
    target_compile_options(${TARGET} PRIVATE -Wall -Wextra -Wno-unused-parameter)
    target_compile_definitions(${TARGET} PRIVATE
        FW_MAJOR=${FW_MAJOR} FW_MINOR=${FW_MINOR} FW_PATCH=${FW_PATCH})
    if (TBYB)
        target_compile_definitions(${TARGET} PRIVATE PICO_CRT0_IMAGE_TYPE_TBYB=1)
    endif()
    if (extra_defs)
        target_compile_definitions(${TARGET} PRIVATE ${extra_defs})
    endif()
    target_link_libraries(${TARGET}
        pico_stdlib
        pico_unique_id
        pico_flash
        pico_sha256
        hardware_adc
        hardware_flash
        hardware_i2c
        hardware_pwm
        hardware_uart
        hardware_watchdog
        tinyusb_device
    )
    # No stdio over USB or UART: TinyUSB is driven directly (no 1200-baud reset trick, no CDC).
    pico_enable_stdio_usb(${TARGET} 0)
    pico_enable_stdio_uart(${TARGET} 0)
    pico_set_binary_version(${TARGET} MAJOR ${FW_IMAGE_MAJOR} MINOR ${FW_IMAGE_MINOR})
    pico_hash_binary(${TARGET})
    pico_add_extra_outputs(${TARGET})
endfunction()

carradio_firmware(carradio_mcu FALSE)
carradio_firmware(carradio_mcu_tbyb TRUE)
# Test image for the revert path: TBYB that never buys (cmake -DCARRADIO_TEST_IMAGES=ON)
if (CARRADIO_TEST_IMAGES)
    carradio_firmware(carradio_mcu_tbyb_nobuy TRUE CARRADIO_NO_BUY=1)
endif()

# A/B partition table (two 2044K slots, rest unpartitioned). Installed once over BOOTSEL,
# before the first plain image; the layout is fixed from then on.
add_custom_command(OUTPUT ${CMAKE_CURRENT_BINARY_DIR}/partition_table.uf2
    COMMAND picotool partition create ${CMAKE_CURRENT_LIST_DIR}/partition_table.json
            ${CMAKE_CURRENT_BINARY_DIR}/partition_table.uf2
    DEPENDS ${CMAKE_CURRENT_LIST_DIR}/partition_table.json
    VERBATIM)
add_custom_target(partition_table ALL DEPENDS ${CMAKE_CURRENT_BINARY_DIR}/partition_table.uf2)
add_dependencies(partition_table carradio_mcu)  # builds picotool first
