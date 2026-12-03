#include "../src/gui/runtime/resolution_follow.h"
#include <cassert>
#include <iostream>
int main(){using namespace crossdesk; ResolutionFollow f; f.enabled=true; f.session=1;
DisplayResolutionInfo host{0,"DISPLAY1",{800,600},{{800,600},{1920,1080}}}; DisplayResolution local{1920,1080};
auto poll=[&](uint64_t now,int screen,bool pending=false,bool failed=false){return f.Poll(now,1,screen,local,host,pending,failed);};
assert(poll(0,1)<0 && poll(449,1)<0 && poll(450,1)==1); assert(poll(460,1,true)<0 && poll(20000,1,false,true)<0);host.current=local; assert(poll(20001,1)<0);local={1234,567}; assert(poll(20002,2)<0 && poll(20452,2)<0);assert(f.feedback=="无匹配模式，保留被控端分辨率");local={800,600};assert(poll(21000,3)<0 && poll(21450,3,true)<0 && poll(21451,3)==0); assert(f.Poll(21452,2,3,local,host,false,false)<0 && !f.enabled);std::cout<<"resolution follow: OK\n";}
