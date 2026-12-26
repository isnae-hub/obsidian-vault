/* LAME 빌드 설정 */
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#define STDC_HEADERS 1
#define HAVE_STDINT_H 1
#define HAVE_STRCHR 1
#define HAVE_MEMCPY 1
#define HAVE_LIMITS_H 1
#define HAVE_ERRNO_H 1
#define HAVE_MPGLIB 1
#define DECODE_ON_THE_FLY 1
#define USE_FAST_LOG 1
#define TAKEHIRO_IEEE754_HACK 1
#define PACKAGE "lame"
#define VERSION "3.100"
typedef float ieee754_float32_t;
typedef double ieee754_float64_t;
