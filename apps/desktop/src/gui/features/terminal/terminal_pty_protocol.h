#pragma once
#include <nlohmann/json.hpp>
#include <cstddef>
#include <cstdint>
#include <string>
namespace crossdesk::terminal::pty {
inline constexpr size_t kMaxChunk=16384,kMaxWire=100000;
inline constexpr uint64_t kFirstRequest=0x70000000;
inline nlohmann::json Encode(const std::string& bytes){auto array=nlohmann::json::array();for(unsigned char c:bytes)array.push_back(c);return array;}
inline bool Decode(const nlohmann::json& array,std::string& bytes){
 if(!array.is_array()||array.size()>kMaxChunk)return false;bytes.clear();bytes.reserve(array.size());
 for(const auto& v:array){if(!v.is_number_unsigned()||v.get<uint64_t>()>255)return false;bytes.push_back(static_cast<char>(v.get<unsigned>()));}return true;
}
// method terminal_pty, arguments {operation,session,bytes?,columns?,rows?}.
// start(columns,rows) uses id as session. Every success result:
// {version:2,session,state,bytes:[u8],exit_code:u32,error:string,accepted:true}.
// input accepted means queued (not execution acknowledged); never replay.
// state: starting/running/exited/closed/failed. Poll after start each <=150ms.
// Authentication and epoch lease are mandatory on host. IDs strictly increase.
}
