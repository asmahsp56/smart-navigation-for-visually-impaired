def detect_obstacle(distance):
    if distance < 0:
        return "Invalid"
    if distance < 2:
        return "Obstacle very close"
    else:
        return "Path is clear"


def duplicate_logic(distance):
    if distance < 0:
        return "Invalid"
    if distance < 2:
        return "Obstacle very close"
    else:
        return "Path is clear"
