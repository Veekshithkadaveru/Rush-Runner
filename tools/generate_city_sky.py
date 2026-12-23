"""Bake the city daylight gradient and cloud shapes into a Filament KTX cubemap."""

from math import atan2, hypot, remainder, tau
from pathlib import Path
from struct import pack


SIZE = 128
DESTINATION = Path(__file__).resolve().parents[1] / "app/src/main/assets/models/city/daylight.ktx"

# Linear RGB colors. The sky is pale at road level and deepens above the buildings.
HORIZON = (0.27, 0.43, 0.55)
ZENITH = (0.07, 0.22, 0.47)
CLOUD_SHADE = (0.56, 0.65, 0.74)
CLOUD_LIGHT = (0.84, 0.85, 0.84)

# Azimuth, elevation, and overlapping ellipses in radians.
CLOUDS = (
    (-0.42, 0.30, ((-0.10, -0.018, 0.134, 0.028), (-0.03, 0.012, 0.085, 0.065),
                   (0.067, 0.000, 0.076, 0.046), (0.14, -0.020, 0.112, 0.025))),
    (0.33, 0.48, ((-0.09, -0.018, 0.100, 0.023), (-0.021, 0.010, 0.072, 0.054),
                  (0.055, -0.003, 0.078, 0.042), (0.13, -0.018, 0.062, 0.020))),
    (0.49, 0.19, ((-0.04, -0.007, 0.100, 0.012), (0.056, 0, 0.086, 0.014))),
)


def smoothstep(start, end, value):
    step = min(1.0, max(0.0, (value - start) / (end - start)))
    return step * step * (3 - 2 * step)


def daylight(x, y, z):
    azimuth = atan2(x, -z)
    elevation = atan2(y, hypot(x, z))
    tint = smoothstep(-0.04, 0.68, elevation)
    sky = tuple(horizon + tint * (zenith - horizon) for horizon, zenith in zip(HORIZON, ZENITH))

    for center, height, lobes in CLOUDS:
        az = remainder(azimuth - center, tau)
        el = elevation - height
        if abs(az) > 0.30 or abs(el) > 0.12:
            continue
        edge = min(((az - a) / width) ** 2 + ((el - e) / tall) ** 2 for a, e, width, tall in lobes)
        opacity = 0.88 * (1 - smoothstep(0.62, 1.25, edge))
        light = smoothstep(-0.028, 0.045, el)
        cloud = tuple(shade + light * (lit - shade) for shade, lit in zip(CLOUD_SHADE, CLOUD_LIGHT))
        sky = tuple(base + opacity * (mist - base) for base, mist in zip(sky, cloud))

    return (*[round(channel * 255) for channel in sky], 255)


def main():
    # KTX1 face order and sampling directions follow the OpenGL cubemap convention.
    faces = (
        lambda u, v: (1, -v, -u), lambda u, v: (-1, -v, u),
        lambda u, v: (u, 1, v), lambda u, v: (u, -1, -v),
        lambda u, v: (u, -v, 1), lambda u, v: (-u, -v, -1),
    )
    rgba, rgba8, unsigned_byte = 0x1908, 0x8058, 0x1401
    header = pack("<13I", 0x04030201, unsigned_byte, 1, rgba, rgba8, rgba, SIZE, SIZE, 0, 0, 6, 1, 0)
    coordinates = [(2 * pixel + 1) / SIZE - 1 for pixel in range(SIZE)]
    with DESTINATION.open("wb") as output:
        output.write(b"\xabKTX 11\xbb\r\n\x1a\n" + header + pack("<I", SIZE * SIZE * 4))
        for face in faces:
            pixels = bytearray()
            for v in coordinates:
                for u in coordinates:
                    pixels.extend(daylight(*face(u, v)))
            output.write(pixels)


if __name__ == "__main__":
    main()
