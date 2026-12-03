#include "../src/gui/rendering/video_geometry.h"
#include <cassert>
#include <climits>
#include <iostream>

int main() {
  using namespace crossdesk;
  for (const int p : {100, 125, 150, 175}) {
    const auto target = FrameScaleTarget(1024, 576, p, 960, 540, 1920, 1020);
    assert(target && target->width == 1024 * p / 100 && target->height == 576 * p / 100);
    for (const float dpi : {1.f, 1.25f, 1.5f}) {
      const auto w = target->width / dpi, h = target->height / dpi;
      for (const float f : {0.f, .25f, .5f, .75f, 1.f}) {
        const auto point = MapVideoPoint(w*f, h*f, w, h, 1024, 576);
        assert(point && std::abs(point->x-f) < .0001f && std::abs(point->y-f) < .0001f);
      }
      assert(!MapVideoPoint(1, 0, w, h+40, 1024, 576));
    }
  }
  assert(!FrameScaleTarget(1920, 1080, 125, 640, 360, 1920, 1040));
  assert(!FrameScaleTarget(320, 180, 100, 640, 360, 1920, 1040));
  assert(!FrameScaleTarget(INT_MAX, INT_MAX, 175, 640, 360, 1920, 1040));
  assert(!FrameScaleTarget(1280, 720, 120, 640, 360, 1920, 1040));
  assert(FrameScaleTarget(853, 479, 150, 640, 360, 1920, 1040)->width == 1280);
  std::cout << "Frame scale and pointer geometry: OK\n";
}
