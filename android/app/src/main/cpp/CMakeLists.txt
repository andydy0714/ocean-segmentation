cmake_minimum_required(VERSION 3.22.1)
project("yolo_obb_jni" CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(NCNN_DIR ${CMAKE_SOURCE_DIR}/ncnn)

add_library(ncnn STATIC IMPORTED)
set_target_properties(ncnn PROPERTIES
    IMPORTED_LOCATION ${NCNN_DIR}/lib/${ANDROID_ABI}/libncnn.a)

# Vulkan 版 ncnn 需要 glslang 在執行期編譯 shader
add_library(glslang STATIC IMPORTED)
set_target_properties(glslang PROPERTIES
    IMPORTED_LOCATION ${NCNN_DIR}/lib/${ANDROID_ABI}/libglslang.a)
add_library(glslang_default_resource_limits STATIC IMPORTED)
set_target_properties(glslang_default_resource_limits PROPERTIES
    IMPORTED_LOCATION ${NCNN_DIR}/lib/${ANDROID_ABI}/libglslang-default-resource-limits.a)

include_directories(${NCNN_DIR}/include)

add_library(yolo_obb_jni SHARED yolo_obb_jni.cpp)

target_compile_options(yolo_obb_jni PRIVATE -fopenmp -O3)
target_link_options(yolo_obb_jni PRIVATE -fopenmp -static-openmp)

target_link_libraries(yolo_obb_jni
    ncnn
    glslang
    glslang_default_resource_limits
    vulkan
    android
    log
    jnigraphics)
