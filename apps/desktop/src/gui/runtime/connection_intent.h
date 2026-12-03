#pragma once
namespace crossdesk {
// Tool connections retain normal authorization/control permission but never
// implicitly open a desktop or enroll in the device wall.
enum class ConnectionIntent { Desktop, Tool, Wall };
constexpr bool OpensDesktop(ConnectionIntent intent) { return intent == ConnectionIntent::Desktop; }
constexpr bool IsWallConnection(ConnectionIntent intent) { return intent == ConnectionIntent::Wall; }
constexpr bool NeedsInteractiveAuthorization(ConnectionIntent intent) { return !IsWallConnection(intent); }
constexpr bool AllowsControl(ConnectionIntent intent) { return !IsWallConnection(intent); }
constexpr bool WantsSessionAudio(ConnectionIntent intent) { return OpensDesktop(intent); }
}
