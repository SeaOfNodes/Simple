package com.seaofnodes.simple.codegen;

/** Memory-management phase. For now it only computes points-to facts;
 *  lifetime selection and allocation/reclamation rewrites come later. */
public final class Allocation {
    public final PointsTo _pointsTo;

    public Allocation(CodeGen code) { _pointsTo = new PointsTo(code); }

    @Override public String toString() { return _pointsTo.toString(); }
}
