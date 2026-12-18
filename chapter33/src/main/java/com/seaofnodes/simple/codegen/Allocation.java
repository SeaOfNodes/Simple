package com.seaofnodes.simple.codegen;

/** Memory-management phase. For now it only computes points-to facts;
 *  lifetime selection and allocation/reclamation rewrites come later. */
public final class Allocation {
    public final PointsTo _pointsTo;
    private final CodeGen _code;

    public Allocation(CodeGen code) {
        _code = code;
        _pointsTo = new PointsTo(code);
    }

    // Diagnostic view, built only on request while stopped at Allocation.
    public CallGraph callGraph() { return new CallGraph(_code); }

    // Experimental, on demand until the signature design has been reviewed.
    public AllocSig2 signatures() { return new AllocSig2(_code); }

    @Override public String toString() { return _pointsTo.toString(); }
}
