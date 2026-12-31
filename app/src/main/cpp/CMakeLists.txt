cmake_minimum_required(VERSION 3.22.1)
project(sana_frame LANGUAGES CXX)

add_library(sana_frame SHARED frame_jni.cpp studio.cpp)
target_link_libraries(sana_frame PRIVATE jnigraphics)
target_compile_features(sana_frame PRIVATE cxx_std_17)
target_compile_options(sana_frame PRIVATE -Wall -Wextra -O2)
