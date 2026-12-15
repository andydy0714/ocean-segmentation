cmake_minimum_required(VERSION 3.22.1)
project("yolo_obb_jni" CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(NCNN_DIR ${CMAKE_SOURCE_DIR}/ncnn)

add_library(ncnn STATIC IMPORTED)
set_target_properties(ncnn PROPERTIES
    IMPORTED_LOCATION ${NCNN_DIR}/lib/${ANDROID_ABI}/libncnn.a)

include_directories(${NCNN_DIR}/include)

add_library(yolo_obb_jni SHARED yolo_obb_jni.cpp)

target_compile_options(yolo_obb_jni PRIVATE -fopenmp -O3)
target_link_options(yolo_obb_jni PRIVATE -fopenmp -static-openmp)

target_link_libraries(yolo_obb_jni
    ncnn
    android
    log
    jnigraphics)
