file(ARCHIVE_EXTRACT INPUT ${CMAKE_CURRENT_SOURCE_DIR}/libraw.tgz DESTINATION ${CMAKE_BINARY_DIR})
set(RAW ${CMAKE_BINARY_DIR}/LibRaw-0.22.3)
add_library(rawcore STATIC
  ${RAW}/src/libraw_c_api.cpp
  ${RAW}/src/libraw_datastream.cpp
  ${RAW}/src/decoders/canon_600.cpp
  ${RAW}/src/decoders/crx.cpp
  ${RAW}/src/decoders/pana8.cpp
  ${RAW}/src/decoders/decoders_dcraw.cpp
  ${RAW}/src/decoders/sonycc.cpp
  ${RAW}/src/decompressors/losslessjpeg.cpp
  ${RAW}/src/decoders/decoders_libraw_dcrdefs.cpp
  ${RAW}/src/decoders/olympus14.cpp
  ${RAW}/src/decoders/decoders_libraw.cpp
  ${RAW}/src/decoders/dng.cpp
  ${RAW}/src/decoders/fp_dng.cpp
  ${RAW}/src/decoders/fuji_compressed.cpp
  ${RAW}/src/decoders/generic.cpp
  ${RAW}/src/decoders/kodak_decoders.cpp
  ${RAW}/src/decoders/load_mfbacks.cpp
  ${RAW}/src/decoders/smal.cpp
  ${RAW}/src/decoders/unpack_thumb.cpp
  ${RAW}/src/decoders/unpack.cpp
  ${RAW}/src/demosaic/aahd_demosaic.cpp
  ${RAW}/src/demosaic/ahd_demosaic.cpp
  ${RAW}/src/demosaic/dcb_demosaic.cpp
  ${RAW}/src/demosaic/dht_demosaic.cpp
  ${RAW}/src/demosaic/misc_demosaic.cpp
  ${RAW}/src/demosaic/xtrans_demosaic.cpp
  ${RAW}/src/integration/dngsdk_glue.cpp
  ${RAW}/src/integration/rawspeed_glue.cpp
  ${RAW}/src/metadata/adobepano.cpp
  ${RAW}/src/metadata/canon.cpp
  ${RAW}/src/metadata/ciff.cpp
  ${RAW}/src/metadata/cr3_parser.cpp
  ${RAW}/src/metadata/epson.cpp
  ${RAW}/src/metadata/exif_gps.cpp
  ${RAW}/src/metadata/fuji.cpp
  ${RAW}/src/metadata/identify_tools.cpp
  ${RAW}/src/metadata/identify.cpp
  ${RAW}/src/metadata/kodak.cpp
  ${RAW}/src/metadata/leica.cpp
  ${RAW}/src/metadata/makernotes.cpp
  ${RAW}/src/metadata/mediumformat.cpp
  ${RAW}/src/metadata/minolta.cpp
  ${RAW}/src/metadata/misc_parsers.cpp
  ${RAW}/src/metadata/nikon.cpp
  ${RAW}/src/metadata/normalize_model.cpp
  ${RAW}/src/metadata/olympus.cpp
  ${RAW}/src/metadata/hasselblad_model.cpp
  ${RAW}/src/metadata/p1.cpp
  ${RAW}/src/metadata/pentax.cpp
  ${RAW}/src/metadata/samsung.cpp
  ${RAW}/src/metadata/sony.cpp
  ${RAW}/src/metadata/tiff.cpp
  ${RAW}/src/postprocessing/aspect_ratio.cpp
  ${RAW}/src/postprocessing/dcraw_process.cpp
  ${RAW}/src/postprocessing/mem_image.cpp
  ${RAW}/src/postprocessing/postprocessing_aux.cpp
  ${RAW}/src/postprocessing/postprocessing_utils_dcrdefs.cpp
  ${RAW}/src/postprocessing/postprocessing_utils.cpp
  ${RAW}/src/preprocessing/ext_preprocess.cpp
  ${RAW}/src/preprocessing/raw2image.cpp
  ${RAW}/src/preprocessing/subtract_black.cpp
  ${RAW}/src/tables/cameralist.cpp
  ${RAW}/src/tables/colorconst.cpp
  ${RAW}/src/tables/colordata.cpp
  ${RAW}/src/tables/wblists.cpp
  ${RAW}/src/utils/curves.cpp
  ${RAW}/src/utils/decoder_info.cpp
  ${RAW}/src/utils/init_close_utils.cpp
  ${RAW}/src/utils/open.cpp
  ${RAW}/src/utils/phaseone_processing.cpp
  ${RAW}/src/utils/read_utils.cpp
  ${RAW}/src/utils/thumb_utils.cpp
  ${RAW}/src/utils/utils_dcraw.cpp
  ${RAW}/src/utils/utils_libraw.cpp
  ${RAW}/src/write/apply_profile.cpp
  ${RAW}/src/write/file_write.cpp
  ${RAW}/src/write/tiff_writer.cpp
  ${RAW}/src/x3f/x3f_parse_process.cpp
  ${RAW}/src/x3f/x3f_utils_patched.cpp
)
target_include_directories(rawcore PUBLIC ${RAW})
target_compile_definitions(rawcore PUBLIC  NO_JASPER NO_LCMS)
target_compile_options(rawcore PRIVATE -w -fvisibility=hidden)
target_sources(stratum PRIVATE raf.cpp)
target_link_libraries(stratum rawcore)
