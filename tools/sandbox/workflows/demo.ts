// Workflows of the demo scenes (tools/sandbox/demo.ps1), loaded by the demo server from its T3 home's workflows folder.
// A definitions file imports nothing: `T3`, `Effect` and `Schema` are handed to it (apps/server/src/workflows/api.ts
// of T3 Code). Synthetic: nothing here leaves the machine.
const { workflow, step, ask, title } = T3;

const quick = (name, value) => step(name, { returns: Schema.Any }, Effect.succeed(value));

// Two steps done, the third fails: the run pauses at it until someone resumes it.
workflow("harbour-notes", { version: 1, payload: Schema.Struct({}) }, () =>
  Effect.gen(function* () {
    yield* title("Tidy the harbour notes");
    yield* quick("Gather the notes", 12);
    yield* quick("Sort them by tide", 12);
    yield* step("Pin them to the notice board", { returns: Schema.Any },
      Effect.fail(new Error("The notice board refused the upload (synthetic failure).")));
  }),
);

// Waits on a person: a question with two choices, one of which needs a reason.
workflow("reef-charts", { version: 1, payload: Schema.Struct({}), asks: { release: "Release" } }, () =>
  Effect.gen(function* () {
    yield* title("Release the reef charts");
    yield* quick("Draw the charts", 3);
    yield* ask("ship", {
      kind: "release",
      title: "Ship the reef charts today?",
      choices: ["Ship", { value: "Hold", description: "Wait for the next tide", requireReason: true }],
    });
  }),
);

// Ends by itself, for a finished row beside the others.
workflow("buoy-count", { version: 1, payload: Schema.Struct({}) }, () =>
  Effect.gen(function* () {
    yield* title("Count the buoys");
    yield* quick("Count the red ones", 7);
    yield* quick("Count the green ones", 5);
  }),
);
