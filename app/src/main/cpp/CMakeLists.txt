cmake_minimum_required(VERSION 3.22.1)
project(rh_darkmode LANGUAGES C)

add_library(rh_darkmode SHARED
    rh_darkmode.c
)

set_target_properties(rh_darkmode PROPERTIES
    C_STANDARD 11
    C_STANDARD_REQUIRED ON
    C_EXTENSIONS OFF
)

target_compile_options(rh_darkmode PRIVATE
    -O3
    -fomit-frame-pointer
    -fno-asynchronous-unwind-tables
    -fno-unwind-tables
    -ffunction-sections
    -fdata-sections
    -fvisibility=hidden
    -fmerge-all-constants
    -Wall
    -Wextra
)

# Standard 16 KB ELF page alignment (Android 15/16 compliant with clean separate W^X segments).
target_link_options(rh_darkmode PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
    -Wl,--gc-sections
    -Wl,--strip-all
    -Wl,--as-needed
)

find_library(jnigraphics-lib jnigraphics REQUIRED)
target_link_libraries(rh_darkmode PRIVATE ${jnigraphics-lib})
