<h1 align="center">Vuelty</h1>
<p align="center"><strong>Discover. Plan. Experience.</strong></p>
<p align="center">Native Android · Kotlin · Jetpack Compose</p>

<p align="center">
  <img src="./docs/graphics/calendar-first.svg" alt="Illustration of a Vuelty trip calendar, with a saved train departure and a museum idea to review." width="880">
</p>

**An automatic itinerary planner, a travel assistant, and an editable calendar in one.** Tell Vuelty what you’re after: “I have a week, I want salsa and nature, and I’ve already booked the first two nights.” Vuelty is designed to turn those preferences and bookings into a practical schedule, not a list of places to copy into another app.

| | What Vuelty is designed to do |
| --- | --- |
| **Discover** | Find experiences, events, places to stay, and transport options that match your interests, dates, and budget. You don’t have to start with a fixed destination. |
| **Plan** | Build a day, a week, or a multi-city route around real opening hours, travel time, breaks, and bookings you’ve already made. Compare options directly on the calendar. |
| **Experience** | Use the same calendar during the trip. Ask for a break, a place to stay, or a new route when plans change. Review proposed changes before applying them; confirmed bookings stay put unless you approve a change. |

## Try the Android preview

The [consolidated Android Preview](https://github.com/alroy214/Vuelty/pull/134) includes an editable 24-hour calendar, **Ask Vuelty** for day and week planning, and online travel-guide browsing for activities and stays. Guide listings are marked separately from verified opening hours and availability.

The [default branch](https://github.com/alroy214/Vuelty/tree/main) is the early app baseline. Vuelty does not purchase tickets or book stays.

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
