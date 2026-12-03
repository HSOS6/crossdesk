/*
 * @Author: DI JUNKUN
 * @Date: 2026-09-22
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _VIDEO_GEOMETRY_H_
#define _VIDEO_GEOMETRY_H_

#include <algorithm>
#include <cmath>
#include <optional>

namespace crossdesk {

struct FrameScaleSize { int width, height; };

// Physical video-area pixels, excluding window chrome. Never approximate a
// requested preset by silently clipping it to the monitor work area.
inline std::optional<FrameScaleSize> FrameScaleTarget(int w, int h, int percent,
    int min_w, int min_h, int max_w, int max_h) {
  if (w <= 0 || h <= 0 || percent < 100 || percent > 175 || percent % 25 != 0)
    return std::nullopt;
  const auto width = (1LL * w * percent + 50) / 100;
  const auto height = (1LL * h * percent + 50) / 100;
  if (width < min_w || height < min_h || width > max_w || height > max_h)
    return std::nullopt;
  return FrameScaleSize{static_cast<int>(width), static_cast<int>(height)};
}

struct VideoPoint {
  float x;
  float y;
};

// Area dimensions and pointer positions must use the same coordinate space.
// Slint supplies both in logical pixels; remote input is resolution
// independent.
inline std::optional<VideoPoint> MapVideoPoint(float x, float y,
                                               float area_width,
                                               float area_height,
                                               int video_width,
                                               int video_height) {
  if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(area_width) ||
      !std::isfinite(area_height) || area_width <= 0 || area_height <= 0 ||
      video_width <= 0 || video_height <= 0) {
    return std::nullopt;
  }

  const double scale =
      std::min(static_cast<double>(area_width) / video_width,
               static_cast<double>(area_height) / video_height);
  const double width = video_width * scale;
  const double height = video_height * scale;
  const double left = (area_width - width) * 0.5;
  const double top = (area_height - height) * 0.5;
  // Logical float dimensions can differ by a fraction of a pixel after DPI
  // conversion. Permit rounding noise at the image edge, not letterbox clicks.
  constexpr double epsilon = 0.001;
  if (x < 0 || y < 0 || x > area_width || y > area_height ||
      x < left - epsilon || x > left + width + epsilon ||
      y < top - epsilon || y > top + height + epsilon) return std::nullopt;
  return VideoPoint{static_cast<float>(std::clamp((x - left) / width, 0.0, 1.0)),
                    static_cast<float>(std::clamp((y - top) / height, 0.0, 1.0))};
}

}  // namespace crossdesk

#endif