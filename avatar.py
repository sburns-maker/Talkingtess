"""Optional muted motion clips; only fixed local filenames are served."""
STATES=("idle","listening","thinking")
def assets(private):
    result={}
    for state in STATES:
        p=private/("tess-"+state+".mp4")
        if p.is_file(): result[state]=p
    return result
def clip(private,state):
    return assets(private).get(state)
