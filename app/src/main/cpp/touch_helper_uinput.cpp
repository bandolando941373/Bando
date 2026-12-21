// Standalone Linux uinput multi-touch helper executed via Shizuku or root.
// Adds ONE extra virtual finger (slot 9) to the touchscreen event stream
// so real user fingers on lower slots remain untouched.
//
// Stdin protocol (line-delimited ASCII):
//   DOWN <x_px> <y_px>
//   MOVE <x_px> <y_px>
//   UP
//   QUIT

#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <iostream>
#include <linux/uinput.h>
#include <sstream>
#include <string>
#include <unistd.h>

namespace {

constexpr int kVirtualSlot = 9;
constexpr int kTrackingId = 9001;

bool emitEvent(int fd, uint16_t type, uint16_t code, int32_t value) {
    struct input_event ev {};
    ev.type = type;
    ev.code = code;
    ev.value = value;
    return write(fd, &ev, sizeof(ev)) == static_cast<ssize_t>(sizeof(ev));
}

bool syncFrame(int fd) {
    return emitEvent(fd, EV_SYN, SYN_REPORT, 0);
}

int openVirtualTouchDevice(int max_x, int max_y) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) return -1;

    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TOUCH_MAJOR);
    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);

    struct uinput_abs_setup abs_setup {};
    abs_setup.code = ABS_MT_SLOT;
    abs_setup.absinfo.minimum = 0;
    abs_setup.absinfo.maximum = 9;
    ioctl(fd, UI_ABS_SETUP, &abs_setup);

    abs_setup = {};
    abs_setup.code = ABS_MT_TRACKING_ID;
    abs_setup.absinfo.minimum = 0;
    abs_setup.absinfo.maximum = 65535;
    ioctl(fd, UI_ABS_SETUP, &abs_setup);

    abs_setup = {};
    abs_setup.code = ABS_MT_POSITION_X;
    abs_setup.absinfo.minimum = 0;
    abs_setup.absinfo.maximum = max_x;
    ioctl(fd, UI_ABS_SETUP, &abs_setup);

    abs_setup = {};
    abs_setup.code = ABS_MT_POSITION_Y;
    abs_setup.absinfo.minimum = 0;
    abs_setup.absinfo.maximum = max_y;
    ioctl(fd, UI_ABS_SETUP, &abs_setup);

    abs_setup = {};
    abs_setup.code = ABS_MT_TOUCH_MAJOR;
    abs_setup.absinfo.minimum = 0;
    abs_setup.absinfo.maximum = 64;
    ioctl(fd, UI_ABS_SETUP, &abs_setup);

    struct uinput_setup usetup {};
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor = 0x18d1;
    usetup.id.product = 0x4ee7;
    std::snprintf(usetup.name, UINPUT_MAX_NAME_SIZE, "CueSightVirtualFinger");

    if (ioctl(fd, UI_DEV_SETUP, &usetup) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        close(fd);
        return -1;
    }
    return fd;
}

} // namespace

int main(int argc, char** argv) {
    int max_x = 1080;
    int max_y = 2400;
    if (argc >= 3) {
        max_x = std::max(320, std::atoi(argv[1]));
        max_y = std::max(320, std::atoi(argv[2]));
    }

    int fd = openVirtualTouchDevice(max_x, max_y);
    if (fd < 0) {
        std::fprintf(stderr, "ERR uinput_open %s\n", std::strerror(errno));
        return 2;
    }
    std::printf("READY %d %d\n", max_x, max_y);
    std::fflush(stdout);

    bool finger_down = false;
    std::string line;
    while (std::getline(std::cin, line)) {
        std::istringstream iss(line);
        std::string cmd;
        iss >> cmd;
        if (cmd == "DOWN") {
            int x = 0, y = 0;
            iss >> x >> y;
            emitEvent(fd, EV_ABS, ABS_MT_SLOT, kVirtualSlot);
            emitEvent(fd, EV_ABS, ABS_MT_TRACKING_ID, kTrackingId);
            emitEvent(fd, EV_ABS, ABS_MT_POSITION_X, std::max(0, std::min(x, max_x)));
            emitEvent(fd, EV_ABS, ABS_MT_POSITION_Y, std::max(0, std::min(y, max_y)));
            emitEvent(fd, EV_ABS, ABS_MT_TOUCH_MAJOR, 12);
            emitEvent(fd, EV_KEY, BTN_TOUCH, 1);
            syncFrame(fd);
            finger_down = true;
            std::printf("OK DOWN\n");
            std::fflush(stdout);
        } else if (cmd == "MOVE" && finger_down) {
            int x = 0, y = 0;
            iss >> x >> y;
            emitEvent(fd, EV_ABS, ABS_MT_SLOT, kVirtualSlot);
            emitEvent(fd, EV_ABS, ABS_MT_POSITION_X, std::max(0, std::min(x, max_x)));
            emitEvent(fd, EV_ABS, ABS_MT_POSITION_Y, std::max(0, std::min(y, max_y)));
            syncFrame(fd);
        } else if (cmd == "UP" && finger_down) {
            emitEvent(fd, EV_ABS, ABS_MT_SLOT, kVirtualSlot);
            emitEvent(fd, EV_ABS, ABS_MT_TRACKING_ID, -1);
            emitEvent(fd, EV_KEY, BTN_TOUCH, 0);
            syncFrame(fd);
            finger_down = false;
            std::printf("OK UP\n");
            std::fflush(stdout);
        } else if (cmd == "QUIT") {
            break;
        }
    }

    if (finger_down) {
        emitEvent(fd, EV_ABS, ABS_MT_SLOT, kVirtualSlot);
        emitEvent(fd, EV_ABS, ABS_MT_TRACKING_ID, -1);
        emitEvent(fd, EV_KEY, BTN_TOUCH, 0);
        syncFrame(fd);
    }
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return 0;
}
