package com.monindo.protocol.modbus.server;

import com.monindo.protocol.modbus.CoilValues;
import com.monindo.protocol.modbus.RegisterValues;

/** A model that passes the mandatory operations on, for tests that change one of them. */
class Forwarding implements ModbusDataModel {

    private final ModbusDataModel next;

    Forwarding(ModbusDataModel next) {
        this.next = next;
    }

    @Override
    public CoilValues readCoils(RequestContext context, int address, int quantity) {
        return next.readCoils(context, address, quantity);
    }

    @Override
    public CoilValues readDiscreteInputs(RequestContext context, int address, int quantity) {
        return next.readDiscreteInputs(context, address, quantity);
    }

    @Override
    public RegisterValues readHoldingRegisters(RequestContext context, int address, int quantity) {
        return next.readHoldingRegisters(context, address, quantity);
    }

    @Override
    public RegisterValues readInputRegisters(RequestContext context, int address, int quantity) {
        return next.readInputRegisters(context, address, quantity);
    }

    @Override
    public void writeCoils(RequestContext context, int address, CoilValues values) {
        next.writeCoils(context, address, values);
    }

    @Override
    public void writeRegisters(RequestContext context, int address, RegisterValues values) {
        next.writeRegisters(context, address, values);
    }
}
