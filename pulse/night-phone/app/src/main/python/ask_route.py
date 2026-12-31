"""Choose an evidence source before opening a record or deciding on a calculation."""
import re

from bodyreadout import ask_tools


def prompt(question):
    return """Classify the information needed to answer the question. Return ONE label only.
GENERAL = explain a concept, when it applies, or how it works using general knowledge.
RECORDS = read or calculate from personal measurements, logs, or app features.
FOLLOWUP = continue a previous calculation or refer to earlier results.
Question: """ + question + "\nLabel:"


def step(question, previous, raw, state):
    stage = state["review"]
    label = raw.strip(" .*\n`").upper()
    prior = state.get("prior") or []

    def ask(review, text):
        state["review"] = review
        return dict(prompt=text, state=state)

    def planner(followup):
        # The router and general explanations see only the current question.
        # The data planner can use previous evidence, never a draft definition.
        context = state.pop("conversation", "") if followup else ""
        if previous:
            context += "Previous plan: " + previous + "\n"
        return dict(prompt=context + ask_tools.instructions() + "Question: " + question + "\nPlan:",
                    state=dict(review="plan", prior=prior, followup=followup))

    def retry():
        if state.get("retry_reason"):
            return dict(text="I couldn’t verify a general explanation of that term.", title="General explanation",
                        details="No personal records were consulted.", memory=prior)
        state["retry_reason"] = "definition"
        return ask("concept", "Explain the concept and when it applies in one plain sentence ending with a "
                   "period. No examples, advice, personal information or numbers.\nQuestion: " + question + "\nAnswer:")

    if stage == "route":
        if label in {"RECORDS", "FOLLOWUP"}:
            return planner(label == "FOLLOWUP")
        if label != "GENERAL":
            if state.get("route_retry"):
                return dict(text="Are you asking for a general explanation or about your own records?",
                            title="Ask BodyReadout", details="No records were consulted.", memory=prior)
            state["route_retry"] = True
            return ask("route", "Choose GENERAL for knowledge, RECORDS for data or FOLLOWUP for a previous "
                       "answer. Return one word.\nQuestion: " + question + "\nChoice:")
        return ask("concept", "Answer general wellness questions in one or two plain sentences. "
                   "Explain what the concept means or when it applies, as asked. Do not invent a universal "
                   "threshold. No personal claims, numbers, advice, diagnosis or treatment. "
                   "If the question requires personal records or app features, answer only DATA.\n"
                   "Question: " + question + "\nAnswer:")
    if stage == "concept":
        if label == "DATA":
            return planner(False)
        draft = raw.strip()
        if (not draft or len(draft) > 520 or not draft.endswith(".") or
                re.search(r"\d|[{}<>\[\]`]|https?://|\b(?:your (?:records|readings|data)|"
                          r"should|medication|prescribe|dosage|diagnos\w*|treat\w*|must)\b",draft,re.I)):
            return retry()
        state["definition"] = draft
        return ask("concept_review", "Is this a general, accurate answer to the question without personalized "
                   "advice or claims about records? Answer only YES or NO.\nDefinition: " + draft +
                   "\nQuestion: " + question + "\nAnswer:")
    if stage == "concept_review" and label == "YES":
        return dict(text=state["definition"], title="General explanation · Gemini Nano",
                    details="Generated on this phone from general knowledge. No personal records were consulted.",
                    memory=prior)
    return retry()
