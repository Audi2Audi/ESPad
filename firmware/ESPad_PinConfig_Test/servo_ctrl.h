#ifndef SERVO_CTRL_H
#define SERVO_CTRL_H

#include <ESP32Servo.h>

Servo servoObjects[40];
bool servoAttached[40] = { false };

inline void handleSetAngleCommand(Stream& out, const String& line) {
  int firstSpace = line.indexOf(' ');
  int secondSpace = line.indexOf(' ', firstSpace + 1);

  if (firstSpace < 0 || secondSpace < 0) {
    out.println("NACK: expected 'SETA <role> <0-180>'");
    return;
  }

  String role = line.substring(firstSpace + 1, secondSpace);
  String angleStr = line.substring(secondSpace + 1);
  angleStr.trim();

  bool looksNumeric = angleStr.length() > 0;
  for (unsigned int i = 0; i < angleStr.length(); i++) {
    if (!isDigit(angleStr[i])) { looksNumeric = false; break; }
  }
  int angle = angleStr.toInt();
  if (!looksNumeric || angle < 0 || angle > 180) {
    out.println("NACK: value must be a number 0-180");
    return;
  }

  uint8_t gpio = getPin("train", role.c_str(), 255);
  if (gpio == 255) {
    out.print("NACK: role '");
    out.print(role);
    out.println("' has no saved pin — assign it first via a JSON payload");
    return;
  }

  if (!servoAttached[gpio]) {
    servoObjects[gpio].setPeriodHertz(50);
    servoObjects[gpio].attach(gpio, 500, 2400);
    servoAttached[gpio] = true;
  }
  servoObjects[gpio].write(angle);

  out.print("OK: role '");
  out.print(role);
  out.print("' (GPIO ");
  out.print(gpio);
  out.print(") -> ");
  out.print(angle);
  out.println(" deg");
}

#endif
