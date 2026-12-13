<h1 align="center">Vuelty</h1>
<p align="center"><strong>A trip planner built around your calendar.</strong></p>
<p align="center">Native Android · Kotlin · Jetpack Compose</p>

<p align="center">
  <img src="./docs/graphics/calendar-first.svg" alt="Illustration of a Vuelty trip calendar, with a saved train departure and a museum idea to review." width="880">
</p>

**Plan the trip in the same place you’ll use it.** Tell Vuelty what you want to do, review suggestions, and see how the day fits together in an editable calendar.

| | |
| --- | --- |
| **Calendar first** | Move between days, see the full 24-hour timeline and keep booked plans separate from ideas. |
| **Ask in your own words** | Start with a day or a week, ask about a free slot, or look for something to do. |
| **Find places online** | Explore activities and places to stay for your destination. Guide listings are clearly distinguished from verified hours and availability. |
| **You decide what changes** | Review proposed changes before they enter the calendar. Existing bookings are protected. |

## Try the Android preview

The working features above are being developed in Preview branches. To see what’s currently being tested, start with the [consolidated Android Preview](https://github.com/alroy214/Vuelty/pull/134) and its linked checks. The [default branch](https://github.com/alroy214/Vuelty/tree/main) holds the early app baseline.

Vuelty helps you plan. It does not book tickets or stays.

## Project layout

| Path | Purpose |
| --- | --- |
| [`android/`](./android) | Native Android app. Minimum API 26; compile SDK 35, Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9 and JDK 17 on the default branch. |
| [`prototype/`](./prototype) | Standalone web reference for the interaction design. |
| [GitHub Actions](https://github.com/alroy214/Vuelty/actions) | Build checks, emulator tests and Preview artifacts. |

Open `android/` in Android Studio, or run:

```sh
cd android
gradle testDebugUnitTest lintDebug assembleDebug
```

<details>
<summary>About the default-branch demo</summary>

The June 5–8, 2023 itinerary is a sample, not live travel data. Map and wallet in that baseline are placeholders. Its local text import does not guess arrival times. The baseline does not use cloud AI or production signing.

</details>
