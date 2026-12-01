#import <CoreML/CoreML.h>
#import <Metal/Metal.h>
#include <stdint.h>
#include <string.h>

// Core ML specializes a prediction stream for one shape at a time. Two lazy
// streams avoid rebuilding GPU pipelines as short and long phrases alternate.
@interface GovorunAcousticEncoder : NSObject
@property(nonatomic, strong) NSURL *url;
@property(nonatomic, strong) MLModelConfiguration *configuration;
@property(nonatomic, strong) MLModel *shortModel;
@property(nonatomic, strong) MLModel *longModel;
@end
@implementation GovorunAcousticEncoder
@end

bool govorun_coreml_device(char *name, size_t capacity) {
    @autoreleasepool {
        if (@available(macOS 15.0, *)) {
            id<MTLDevice> device = MTLCreateSystemDefaultDevice();
            return device && [device.name getCString:name maxLength:capacity encoding:NSUTF8StringEncoding];
        }
        return false;
    }
}

void *govorun_coreml_open(const char *path) {
    @autoreleasepool {
        if (@available(macOS 15.0, *)) {
            NSURL *url = [NSURL fileURLWithPath:[NSString stringWithUTF8String:path] isDirectory:YES];
            MLModelConfiguration *config = [[MLModelConfiguration alloc] init];
            config.computeUnits = MLComputeUnitsCPUAndGPU;
            @try {
                GovorunAcousticEncoder *encoder = [GovorunAcousticEncoder new];
                encoder.url = url;
                encoder.configuration = config;
                encoder.shortModel = [MLModel modelWithContentsOfURL:url configuration:config error:NULL];
                return encoder.shortModel ? (__bridge_retained void *)encoder : NULL;
            } @catch (NSException *exception) {
                return NULL;
            }
        }
        return NULL;
    }
}

void govorun_coreml_close(void *model) {
    @autoreleasepool { (void)CFBridgingRelease(model); }
}

bool govorun_coreml_encode(void *handle, const float *mel, int frames, float *output, int outputFrames) {
    @autoreleasepool {
        if (frames < 1 || frames > 3000 || outputFrames != (frames + 3) / 4) return false;
        NSInteger width = frames <= 775 ? 775 : 3000;
        MLMultiArray *padded = [[MLMultiArray alloc] initWithShape:@[@1, @64, @(width)]
                                                        dataType:MLMultiArrayDataTypeFloat32 error:NULL];
        MLMultiArray *length = [[MLMultiArray alloc] initWithShape:@[@1] dataType:MLMultiArrayDataTypeInt32 error:NULL];
        if (!padded || !length) return false;
        float *buffer = (float *)padded.dataPointer;
        memset(buffer, 0, 64 * width * sizeof(float));
        for (int band = 0; band < 64; band++) {
            memcpy(buffer + band * width, mel + band * frames, frames * sizeof(float));
        }
        *(int32_t *)length.dataPointer = frames;
        MLDictionaryFeatureProvider *input = [[MLDictionaryFeatureProvider alloc] initWithDictionary:@{
            @"mel": [MLFeatureValue featureValueWithMultiArray:padded],
            @"length": [MLFeatureValue featureValueWithMultiArray:length]
        } error:NULL];
        GovorunAcousticEncoder *encoder = (__bridge GovorunAcousticEncoder *)handle;
        id<MLFeatureProvider> result;
        // Some versions of Core ML raise an Objective-C exception on a failed
        // MPSGraph specialization instead of setting NSError. Keep it inside
        // this bridge so the owning session can retry the original PCM on CPU.
        @try {
            if (width == 3000 && !encoder.longModel) {
                encoder.longModel = [MLModel modelWithContentsOfURL:encoder.url
                                                      configuration:encoder.configuration error:NULL];
            }
            MLModel *model = width == 3000 ? encoder.longModel : encoder.shortModel;
            result = input ? [model predictionFromFeatures:input error:NULL] : nil;
        } @catch (NSException *exception) {
            return false;
        }
        MLMultiArray *head = [result featureValueForName:@"projected"].multiArrayValue;
        if (head.dataType != MLMultiArrayDataTypeFloat32 || head.shape.count != 3 ||
            head.shape[0].intValue != 1 || head.shape[1].intValue < outputFrames ||
            head.shape[2].intValue != 320) return false;
        const float *data = (const float *)head.dataPointer;
        NSInteger rowStride = head.strides[1].integerValue, columnStride = head.strides[2].integerValue;
        for (int t = 0; t < outputFrames; t++) {
            if (columnStride == 1) {
                memcpy(output + t * 320, data + t * rowStride, 320 * sizeof(float));
            } else {
                for (int c = 0; c < 320; c++) output[t * 320 + c] = data[t * rowStride + c * columnStride];
            }
        }
        return true;
    }
}
