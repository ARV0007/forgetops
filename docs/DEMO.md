# The demo, and the 3-minute video

## Three ways to show it

| How | When | What you need |
|---|---|---|
| `demo/replay.html` (double-click) | portfolio, a recruiter's phone | nothing; it's a recording of a real run |
| `scripts/demo.command --fast` | an interview with little time | Docker; about a minute, an answering machine plays the AI |
| `scripts/demo.command` | the video, or somebody who wants to see the real thing | Docker and Ollama; some minutes of waiting |

The page says which one it is. Never claim a recording is live.

## Recording the video on the Mac

1. Close everything private. Make the browser window about 1280 wide.
2. Open `demo/replay.html`. (The recording has no long waits.)
3. Press **Shift + Command + 5**, choose **Record Selected Portion**, drag it around the page. Under **Options** choose
   your microphone. Click **Record**.
4. Tell the story below. Stop with the button in the menu bar. The video lies on the desktop.

## What to say (about 2 minutes 45)

| Time | On the screen | Say |
|---|---|---|
| 0:00 | the headline | "If you ask a company to delete your data, it deletes a row in a database. But what about its AI? I built a system that makes an AI forget a person, and proves it." |
| 0:15 | Priya's message; click **Send her message** | "Priya writes one harmless message to a shop. Watch where it goes." |
| 0:25 | the threads grow | "The AI's logs, its search index, a backup of that index, its memory, the training data, even the trained model. Everything in this colour is Priya." |
| 0:45 | the circles | "Does it matter? An attacker questions the AI. Here it had her data at hand in so many of the tries." *(read the numbers from the page)* |
| 1:05 | click **Priya asks to be forgotten** | "Now she wants to be forgotten. The system makes a plan, because every place needs its own way of forgetting." |
| 1:15 | click **Approve as the privacy officer** | "The one who asks can't approve. That needs a second person." |
| 1:20 | the threads disappear one by one | "The search index is rebuilt without her. The model goes back to a time before her and learns again. Other customers' data stays." |
| 1:50 | the second row of circles | "Then the same attacker comes back. Nothing. If he had found something, the system would have stopped." |
| 2:05 | the seal | "She gets a signed receipt. Anyone can check it, and it doesn't say who she was." |
| 2:20 | scroll slowly | "On every push, an invented customer goes through all of this and is then searched for in the raw files of every database. That test found real bugs in my own system." |
| 2:40 | the headline again | "Java, Spring Boot, Temporal, Kafka, Qdrant and a local AI model. The code is on GitHub." |

## Questions you'll get

- **"Is this live?"** Say what the page says: a recording of a real run, or live on this computer.
- **"Is the shop real?"** No. The shop and its customers are invented; the databases, the erasure and the attacks are real.
- **"Does it work with ChatGPT?"** It erases what a company stores around a model, and models the company trained itself.
  It can't change a model of another company.
- **"Is it in production?"** No. It runs in a test cluster; the server at Oracle is written as code, but not created yet.
