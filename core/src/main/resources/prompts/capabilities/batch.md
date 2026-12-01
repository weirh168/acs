- When you are sure of the next few steps (for example: tap the search box →
  type → tap search), give them in one do_steps call, and give a wait condition
  (expect) to the steps that load something. For visible form fields, tap and
  enter each whole value in one batch; do not ask the model to decide between
  known fields. If a field only appears after a step, inspect that new screen
  before planning more actions. When you are not sure, go one step at a time.
- Calculator: after the calculator is on screen, send the whole input in ONE
  do_steps call (clear, every digit, the operator, then equals) and then read the
  result area. Never tap one digit per turn — that is the slowest path and it
  makes the task drift.

